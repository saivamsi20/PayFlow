package com.payflow.common;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.ClassPathResource;

import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Blocker 1: payflow.chaos.enabled used to reference itself
 * (${payflow.chaos.enabled:false}) and Spring refused to start with a
 * circular placeholder. It must resolve from PAYFLOW_CHAOS_ENABLED with a
 * false default.
 */
class ApplicationYamlPlaceholderTest {

    private static Properties applicationYaml() throws Exception {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        yaml.afterPropertiesSet();
        return yaml.getObject();
    }

    private static String chaosEnabled(Map<String, Object> environment) throws Exception {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new MapPropertySource("env", environment));
        sources.addLast(new PropertiesPropertySource("application.yml", applicationYaml()));
        return new PropertySourcesPropertyResolver(sources).getProperty("payflow.chaos.enabled");
    }

    @Test
    void chaosFlagComesFromItsOwnEnvironmentVariable() throws Exception {
        assertThat(chaosEnabled(Map.of("PAYFLOW_CHAOS_ENABLED", "true"))).isEqualTo("true");
    }

    @Test
    void chaosFlagDefaultsToFalse() throws Exception {
        assertThat(chaosEnabled(Map.of())).isEqualTo("false");
    }

    @Test
    void noPlaceholderInApplicationYamlReferencesItself() throws Exception {
        Properties yaml = applicationYaml();
        for (String name : yaml.stringPropertyNames()) {
            String value = yaml.getProperty(name);
            if (value != null && value.startsWith("${")) {
                String referenced = value.substring(2, value.indexOf(':') > 0 ? value.indexOf(':') : value.length() - 1);
                assertThat(referenced).as("placeholder in %s", name).isNotEqualTo(name);
            }
        }
    }
}
