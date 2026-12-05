package com.faqplatform.core;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

/**
 * 架构约束的可执行版本。
 *
 * <p>README 与 CONTRIBUTING 里写着「core 不依赖任何业务模块」「SPI 只描述能力」，
 * 这类红线靠人记、靠 review 挡，迟早会被一次「先 import 一下快点跑通」破掉。
 * 这里把两条最贵的约束写成测试：违反时构建直接变红，而不是等到半年后想抽模块时才发现拆不开。</p>
 *
 * <p>只锁「依赖方向」，不锁包内结构：类放在哪个子包里是风格问题，禁止的依赖是成本问题。</p>
 */
class LayeringTest {

    /** 只扫描主代码：测试类可以引用任意模块，那不是架构问题。 */
    private static final JavaClasses MAIN_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.faqplatform.core");

    @Test
    void coreMustNotDependOnBusinessModules() {
        ArchRule rule = noClasses()
                .that()
                .resideInAPackage("com.faqplatform.core..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "com.faqplatform.tenant..",
                        "com.faqplatform.faq..",
                        "com.faqplatform.filter..",
                        "com.faqplatform.statistic..",
                        "com.faqplatform.admin..",
                        "com.faqplatform.openapi..",
                        "com.faqplatform.plugin..",
                        "com.faqplatform.config..",
                        "com.faqplatform.web..",
                        "com.faqplatform.cluster..")
                .because("core 是最底层：反向依赖会让模块无法单独复用，也会让 SPI 实现方被迫拖上整个业务栈");

        rule.check(MAIN_CLASSES);
    }

    @Test
    void spiMustStayFreeOfWebAndPersistence() {
        ArchRule rule = noClasses()
                .that()
                .resideInAPackage("com.faqplatform.core.spi..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.springframework.web..", "jakarta.servlet..", "java.sql..", "javax.sql..")
                .because("SPI 是给外部实现方的合同：带上网关或 JDBC 类型，就等于要求所有插件都跑在 Web 容器和关系库上");

        rule.check(MAIN_CLASSES);
    }
}
