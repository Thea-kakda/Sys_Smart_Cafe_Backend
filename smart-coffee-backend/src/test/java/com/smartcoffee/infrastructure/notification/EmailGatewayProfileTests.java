package com.smartcoffee.infrastructure.notification;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class EmailGatewayProfileTests {

    private final ApplicationContextRunner contextRunner =
            new ApplicationContextRunner()
                    .withUserConfiguration(MockEmailGateway.class);

    @Test
    void registersOneMockGatewayForDevelopmentProfile() {
        assertMockGatewayRegisteredFor("development");
    }

    @Test
    void registersOneMockGatewayForLocalProfile() {
        assertMockGatewayRegisteredFor("local");
    }

    @Test
    void registersOneMockGatewayForTestProfile() {
        assertMockGatewayRegisteredFor("test");
    }

    @Test
    void doesNotRegisterMockGatewayForProdProfile() {
        contextRunner
                .withPropertyValues("spring.profiles.active=prod")
                .run(context -> {
                    assertThat(context.getBeansOfType(EmailGateway.class)).isEmpty();
                    assertThat(context).doesNotHaveBean(MockEmailGateway.class);
                });
    }

    private void assertMockGatewayRegisteredFor(String profile) {
        contextRunner
                .withPropertyValues("spring.profiles.active=" + profile)
                .run(context -> {
                    assertThat(context.getBeansOfType(EmailGateway.class)).hasSize(1);
                    assertThat(context.getBean(EmailGateway.class))
                            .isInstanceOf(MockEmailGateway.class);
                });
    }
}
