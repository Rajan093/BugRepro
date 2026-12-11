package io.bugrepro.web;

import io.bugrepro.core.AppContext;
import io.bugrepro.llm.ProviderRegistry;
import io.bugrepro.store.SettingsStore;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** API keys (masked, never returned in full) and the model list. In demo mode keys stay in the browser. */
@RestController
@RequestMapping("/api")
public class SettingsController {

    private static final Set<String> PROVIDERS = Set.of("deepseek", "openrouter", "anthropic", "custom");

    private final AppContext app;

    public SettingsController(AppContext app) {
        this.app = app;
    }

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("demoMode", app.demoMode);
        List<Map<String, Object>> providers = new ArrayList<>();
        for (ProviderRegistry.Provider p : app.providers.providers()) {
            if (p.id().equals("local")) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.id());
            m.put("label", p.label());
            m.put("key", app.demoMode ? null : SettingsStore.mask(app.settings.key(p.id())));
            providers.add(m);
        }
        if (providers.stream().noneMatch(p -> p.get("id").equals("custom"))) {
            providers.add(new LinkedHashMap<>(Map.of("id", "custom", "label", "Custom OpenAI-compatible")));
        }
        out.put("providers", providers);
        out.put("customBaseUrl", app.settings.get("custom.baseUrl"));
        return out;
    }

    public record KeyUpdate(String key, String baseUrl) {}

    @PutMapping("/settings/keys/{provider}")
    public ResponseEntity<?> setKey(@PathVariable String provider, @RequestBody KeyUpdate u) {
        if (app.demoMode) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "keys stay in your browser in the demo"));
        if (!PROVIDERS.contains(provider)) return ResponseEntity.badRequest().body(Map.of("error", "unknown provider"));
        if (provider.equals("custom")) app.settings.set("custom.baseUrl", u.baseUrl());
        if (u.key() != null && !u.key().isBlank()) app.settings.setKey(provider, u.key().trim());
        return ResponseEntity.ok(settings());
    }

    @DeleteMapping("/settings/keys/{provider}")
    public ResponseEntity<?> removeKey(@PathVariable String provider) {
        if (app.demoMode) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        app.settings.removeKey(provider);
        if (provider.equals("custom")) app.settings.set("custom.baseUrl", null);
        return ResponseEntity.ok(settings());
    }

    /** Lists models; the browser may pass keys it holds (demo mode), which are used for this call only. */
    @PostMapping("/models")
    public List<ProviderRegistry.ModelInfo> models(@RequestBody(required = false) Map<String, String> keys) {
        return app.providers.listModels(keys == null ? Map.of() : keys);
    }
}
