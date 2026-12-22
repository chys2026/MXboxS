package com.ssmhdssmhd.mxboxs.player.exo;

import com.ssmhdssmhd.mxboxs.setting.Setting;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 由内置广告标记/URI 特征与用户自定义规则、命名片段组装出结构化规则列表。 */
public final class HlsRulesProvider {

    private HlsRulesProvider() {}

    public static List<HlsManifestCleaner.Rule> get() {
        List<HlsManifestCleaner.Rule> rules = new ArrayList<>();

        rules.add(HlsManifestCleaner.Rule.builder("builtin.uri")
                .uriPatterns("(^|[/?&=_.-])(adjump|ads?|adv|advert(?:isement|ising)?|commercial|preroll|pre-roll|midroll|mid-roll|postroll|post-roll|sponsor|scte|vast|vmap|interstitial|bumper)([/?&=_.-]|$)")
                .minimumSignals(1)
                .build());
        rules.add(HlsManifestCleaner.Rule.builder("builtin.marker")
                .requireAdMarker()
                .minimumSignals(1)
                .build());

        for (Setting.CustomFilterRule rule : Setting.getCustomFilterRules()) {
            if (rule.value == null || rule.value.trim().isEmpty()) continue;
            String value = rule.value.trim();
            if (rule.type == Setting.CustomFilterRule.DOMAIN) {
                rules.add(HlsManifestCleaner.Rule.builder("user.domain." + value)
                        .segmentHosts(value)
                        .minimumSignals(1)
                        .build());
            } else {
                rules.add(HlsManifestCleaner.Rule.builder("user.keyword." + value)
                        .uriPatterns(Pattern.quote(value))
                        .minimumSignals(1)
                        .build());
            }
        }

        for (Setting.FilterSnippet snippet : Setting.getFilterSnippets()) {
            if (!snippet.enabled || snippet.pattern.isEmpty()) continue;
            HlsManifestCleaner.Rule.Builder builder = HlsManifestCleaner.Rule.builder("snippet." + snippet.name);
            builder.uriPatterns(snippet.pattern);
            builder.minimumSignals(1);
            try {
                rules.add(builder.build());
            } catch (RuntimeException ignored) {
            }
        }
        return rules;
    }
}
