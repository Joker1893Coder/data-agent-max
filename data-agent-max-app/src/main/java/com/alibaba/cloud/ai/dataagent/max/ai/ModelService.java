/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.ai;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;

import com.alibaba.cloud.ai.dataagent.max.common.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** JDBC-backed model configuration service with safe DTOs and encrypted secrets. */
@Service
public class ModelService {

    private static final String SELECT_COLUMNS = "SELECT id, name, provider, model, base_url, api_key_secret, "
            + "enabled, is_default, temperature, timeout_seconds, protocol, max_tokens FROM model_config ";

    private static final RowMapper<StoredModel> ROW_MAPPER = (resultSet, rowNum) -> new StoredModel(
            resultSet.getLong("id"), resultSet.getString("name"), resultSet.getString("provider"),
            resultSet.getString("model"), resultSet.getString("base_url"),
            resultSet.getString("api_key_secret"), resultSet.getBoolean("enabled"),
            resultSet.getBoolean("is_default"), resultSet.getDouble("temperature"),
            resultSet.getInt("timeout_seconds"), resultSet.getString("protocol"),
            resultSet.getInt("max_tokens"));

    private final JdbcTemplate jdbcTemplate;
    private final SecretCipher secretCipher;
    private final ModelClient modelClient;

    public ModelService(JdbcTemplate jdbcTemplate, SecretCipher secretCipher, ModelClient modelClient) {
        this.jdbcTemplate = jdbcTemplate;
        this.secretCipher = secretCipher;
        this.modelClient = modelClient;
    }

    public List<ModelView> list(boolean includeDisabled) {
        String where = includeDisabled ? "" : "WHERE enabled = TRUE ";
        return jdbcTemplate.query(SELECT_COLUMNS + where + "ORDER BY is_default DESC, id", ROW_MAPPER)
                .stream().map(this::toView).toList();
    }

    public ModelView get(long id) {
        return toView(findStored(id));
    }

    public Optional<ModelView> defaultView() {
        return jdbcTemplate.query(SELECT_COLUMNS
                + "WHERE enabled = TRUE AND is_default = TRUE ORDER BY id LIMIT 1", ROW_MAPPER)
                .stream().findFirst().map(this::toView);
    }

    @Transactional
    public ModelView create(ModelRequest request) {
        Draft draft = draft(null, request);
        boolean makeDefault = request.isDefault() != null ? request.isDefault()
                : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM model_config WHERE is_default = TRUE",
                        Integer.class) == 0;
        if (makeDefault) {
            jdbcTemplate.update("UPDATE model_config SET is_default = FALSE WHERE is_default = TRUE");
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO model_config(name, provider, model, base_url, api_key_secret, enabled, "
                            + "is_default, temperature, timeout_seconds, protocol, max_tokens) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] { "id" });
            statement.setString(1, draft.name());
            statement.setString(2, draft.provider().id());
            statement.setString(3, draft.model());
            statement.setString(4, draft.baseUrl());
            statement.setString(5, draft.apiKeySecret());
            statement.setBoolean(6, draft.enabled());
            statement.setBoolean(7, makeDefault);
            statement.setDouble(8, draft.temperature());
            statement.setInt(9, draft.timeoutSeconds());
            statement.setString(10, draft.protocol().name());
            statement.setInt(11, draft.maxTokens());
            return statement;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("数据库未返回模型配置 ID");
        }
        return get(key.longValue());
    }

    @Transactional
    public ModelView update(long id, ModelRequest request) {
        StoredModel existing = findStored(id);
        Draft draft = draft(existing, request);
        boolean makeDefault = request.isDefault() == null ? existing.isDefault() : request.isDefault();
        if (makeDefault) {
            jdbcTemplate.update("UPDATE model_config SET is_default = FALSE WHERE id <> ?", id);
        }
        String secret = draft.provider() == ModelProvider.LOCAL ? null
                : request.apiKey() == null || request.apiKey().isBlank()
                        ? existing.apiKeySecret() : encrypt(request.apiKey());
        jdbcTemplate.update("UPDATE model_config SET name = ?, provider = ?, model = ?, base_url = ?, "
                + "api_key_secret = ?, enabled = ?, is_default = ?, temperature = ?, timeout_seconds = ?, "
                + "protocol = ?, max_tokens = ? "
                + "WHERE id = ?", draft.name(), draft.provider().id(), draft.model(), draft.baseUrl(), secret,
                draft.enabled(), makeDefault, draft.temperature(), draft.timeoutSeconds(), draft.protocol().name(),
                draft.maxTokens(), id);
        if (makeDefault && !draft.enabled()) {
            jdbcTemplate.update("UPDATE model_config SET is_default = FALSE WHERE id = ?", id);
            reassignDefault();
        }
        return get(id);
    }

    @Transactional
    public ModelView activate(long id) {
        findStored(id);
        jdbcTemplate.update("UPDATE model_config SET is_default = FALSE WHERE is_default = TRUE");
        jdbcTemplate.update("UPDATE model_config SET enabled = TRUE, is_default = TRUE WHERE id = ?", id);
        return get(id);
    }

    @Transactional
    public void delete(long id) {
        StoredModel existing = findStored(id);
        jdbcTemplate.update("DELETE FROM model_config WHERE id = ?", id);
        if (existing.isDefault()) {
            reassignDefault();
        }
    }

    /** A successful result means this invocation received a real response; it is not a provider certification. */
    public ModelTestResult test(long id) {
        long started = System.nanoTime();
        try {
            ModelConnection connection = toConnection(findStored(id));
            if (!connection.configured()) {
                return result(false, "未配置 API 密钥；可通过更新模型或对应环境变量配置", started);
            }
            if (ModelProvider.from(connection.provider()) == ModelProvider.LOCAL) {
                return result(true, "本地确定性规划器可用（未调用外部模型）", started);
            }
            String response = modelClient.chat(connection,
                    "You are a connectivity probe. Return only the requested compact JSON.",
                    "Return exactly {\"sql\":\"SELECT 1 AS ok\",\"answer\":\"ok\"}.");
            if (response == null || response.isBlank()) {
                return result(false, "模型返回了空响应", started);
            }
            return result(true, "连接成功，本次调用已收到真实模型响应", started);
        }
        catch (RuntimeException exception) {
            String message = exception.getMessage();
            return result(false, message == null || message.isBlank() ? "模型连接测试失败" : message, started);
        }
    }

    /** Resolve an explicitly selected model, or the default/first configured enabled model. */
    public Optional<ModelConnection> resolveForPlanning(Long modelId) {
        if (modelId != null) {
            StoredModel selected = findStored(modelId);
            if (!selected.enabled()) {
                throw new IllegalArgumentException("所选模型未启用");
            }
            ModelConnection connection = toConnection(selected);
            return connection.configured() ? Optional.of(connection) : Optional.empty();
        }
        List<StoredModel> enabled = jdbcTemplate.query(SELECT_COLUMNS
                + "WHERE enabled = TRUE ORDER BY is_default DESC, id", ROW_MAPPER);
        for (StoredModel stored : enabled) {
            ModelConnection connection = toConnection(stored);
            if (connection.configured()) {
                return Optional.of(connection);
            }
        }
        return Optional.empty();
    }

    private Draft draft(StoredModel existing, ModelRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        ModelProvider provider = ModelProvider.from(request.provider() != null ? request.provider()
                : existing == null ? null : existing.provider());
        String name = choose(request.name(), existing == null ? null : existing.name());
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("模型显示名称不能为空");
        }
        name = bounded(name.trim(), 100, "模型显示名称");
        String model = choose(request.model(), existing == null ? null : existing.model());
        if (model == null || model.isBlank()) {
            model = provider.defaultModel();
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("自定义模型必须提供 model");
        }
        model = bounded(model.trim(), 120, "模型名称");
        String baseUrl = choose(request.baseUrl(), existing == null ? null : existing.baseUrl());
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = provider.defaultBaseUrl();
        }
        if (provider != ModelProvider.LOCAL && (baseUrl == null || baseUrl.isBlank())) {
            throw new IllegalArgumentException("自定义模型必须提供 baseUrl");
        }
        baseUrl = bounded(baseUrl == null ? "" : baseUrl.trim(), 500, "模型地址");
        boolean enabled = request.enabled() == null
                ? existing == null || existing.enabled() : request.enabled();
        double temperature = request.temperature() == null
                ? existing == null ? 0.1 : existing.temperature() : request.temperature();
        if (!Double.isFinite(temperature) || temperature < 0 || temperature > 2) {
            throw new IllegalArgumentException("temperature 必须在 0 到 2 之间");
        }
        int timeout = request.timeoutSeconds() == null
                ? existing == null ? 45 : existing.timeoutSeconds() : request.timeoutSeconds();
        if (timeout < 1 || timeout > 300) {
            throw new IllegalArgumentException("timeoutSeconds 必须在 1 到 300 之间");
        }
        ModelProtocol protocol = ModelProtocol.from(request.protocol() != null ? request.protocol()
                : existing == null ? null : existing.protocol());
        int maxTokens = request.maxTokens() == null
                ? existing == null ? 4096 : existing.maxTokens() : request.maxTokens();
        if (maxTokens < 1 || maxTokens > 1_000_000) {
            throw new IllegalArgumentException("maxTokens 必须在 1 到 1000000 之间");
        }
        String secret = existing == null ? null : existing.apiKeySecret();
        if (existing == null && request.apiKey() != null && !request.apiKey().isBlank()) {
            secret = encrypt(request.apiKey());
        }
        if (provider == ModelProvider.LOCAL) {
            secret = null;
            baseUrl = "";
            model = LocalPlanner.MODEL;
        }
        return new Draft(name, provider, model, baseUrl, secret, enabled, temperature, timeout, protocol, maxTokens);
    }

    private String encrypt(String apiKey) {
        String value = apiKey.trim();
        if (value.length() > 512) {
            throw new IllegalArgumentException("API 密钥长度不能超过 512 个字符");
        }
        return secretCipher.encrypt(value);
    }

    private StoredModel findStored(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + "WHERE id = ?", ROW_MAPPER, id)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("模型配置不存在: " + id));
    }

    private ModelConnection toConnection(StoredModel stored) {
        ModelProvider provider = ModelProvider.from(stored.provider());
        String apiKey = stored.apiKeySecret() == null || stored.apiKeySecret().isBlank()
                ? provider.environmentApiKey() : secretCipher.decrypt(stored.apiKeySecret());
        return new ModelConnection(stored.id(), stored.name(), provider.id(), stored.model(), stored.baseUrl(),
                apiKey, stored.enabled(), stored.isDefault(), stored.temperature(), stored.timeoutSeconds(),
                ModelProtocol.from(stored.protocol()), stored.maxTokens());
    }

    private ModelView toView(StoredModel stored) {
        ModelProvider provider = ModelProvider.from(stored.provider());
        boolean configured = provider == ModelProvider.LOCAL
                || stored.apiKeySecret() != null && !stored.apiKeySecret().isBlank()
                || provider.environmentApiKey() != null;
        return new ModelView(stored.id(), stored.name(), provider.id(), stored.model(), stored.baseUrl(),
                stored.enabled(), stored.isDefault(), configured, stored.temperature(), stored.timeoutSeconds(),
                ModelProtocol.from(stored.protocol()).name(), stored.maxTokens());
    }

    private void reassignDefault() {
        List<Long> ids = jdbcTemplate.query("SELECT id FROM model_config WHERE enabled = TRUE ORDER BY id LIMIT 1",
                (resultSet, rowNum) -> resultSet.getLong(1));
        jdbcTemplate.update("UPDATE model_config SET is_default = FALSE WHERE is_default = TRUE");
        if (!ids.isEmpty()) {
            jdbcTemplate.update("UPDATE model_config SET is_default = TRUE WHERE id = ?", ids.get(0));
        }
    }

    private static ModelTestResult result(boolean success, String message, long started) {
        return new ModelTestResult(success, message, (System.nanoTime() - started) / 1_000_000);
    }

    private static String choose(String requested, String existing) {
        return requested == null ? existing : requested;
    }

    private static String bounded(String value, int max, String label) {
        if (value.length() > max) {
            throw new IllegalArgumentException(label + "长度不能超过 " + max + " 个字符");
        }
        return value;
    }

    private record StoredModel(long id, String name, String provider, String model, String baseUrl,
            String apiKeySecret, boolean enabled, boolean isDefault, double temperature, int timeoutSeconds,
            String protocol, int maxTokens) {
    }

    private record Draft(String name, ModelProvider provider, String model, String baseUrl, String apiKeySecret,
            boolean enabled, double temperature, int timeoutSeconds, ModelProtocol protocol, int maxTokens) {
    }

}
