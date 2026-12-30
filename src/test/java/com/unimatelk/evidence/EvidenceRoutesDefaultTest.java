package com.unimatelk.evidence;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class EvidenceRoutesDefaultTest {
    private final WebApplicationContextRunner context = new WebApplicationContextRunner()
            .withUserConfiguration(EvidenceController.class)
            .withBean(EvidenceGovernance.class, () -> mock(EvidenceGovernance.class));

    @Test
    void evidenceRoutesRequireTheExplicitFeatureSwitch() {
        context.run(disabled -> assertThat(disabled).doesNotHaveBean(EvidenceController.class));
        context.withPropertyValues("app.moderation-evidence.enabled=true")
                .run(enabled -> assertThat(enabled).hasSingleBean(EvidenceController.class));
    }
}
