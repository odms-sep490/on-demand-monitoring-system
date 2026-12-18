package com.ondemandmonitoring.media.architecture;

import com.ondemandmonitoring.common.entity.BaseEntity;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.ondemandmonitoring.media.domain.MediaAsset;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Version;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

@AnalyzeClasses(packages = "com.ondemandmonitoring", importOptions = ImportOption.DoNotIncludeTests.class)
class MediaModuleArchitectureTest {
    @ArchTest
    static final ArchRule MEDIA_MUST_NOT_ACCESS_OTHER_MODULE_REPOSITORIES =
            noClasses().that().resideInAPackage("..media..")
                    .should().dependOnClassesThat(new DescribedPredicate<>("repositories owned by other modules") {
                        @Override
                        public boolean test(JavaClass type) {
                            return type.getPackageName().startsWith("com.ondemandmonitoring.")
                                    && type.getPackageName().contains(".repository")
                                    && !type.getPackageName().startsWith("com.ondemandmonitoring.media.repository");
                        }
                    });

    @ArchTest
    static final ArchRule MEDIA_MUST_USE_OTHER_MODULE_SERVICE_CONTRACTS =
            noClasses().that().resideInAPackage("..media..")
                    .should().dependOnClassesThat(new DescribedPredicate<>("service implementations owned by other modules") {
                        @Override
                        public boolean test(JavaClass type) {
                            return type.getPackageName().startsWith("com.ondemandmonitoring.")
                                    && type.getPackageName().contains(".service.impl")
                                    && !type.getPackageName().startsWith("com.ondemandmonitoring.media.");
                        }
                    });

    @ArchTest
    static final ArchRule CONTROLLERS_MUST_NOT_ACCESS_REPOSITORIES =
            noClasses().that().resideInAPackage("..media.controller..")
                    .should().dependOnClassesThat().resideInAPackage("..repository..");

    @ArchTest
    static final ArchRule CONTROLLERS_MUST_USE_SERVICE_INTERFACES =
            noClasses().that().resideInAPackage("..media.controller..")
                    .should().dependOnClassesThat().resideInAPackage("..service.impl..");

    @ArchTest
    static final ArchRule MEDIA_SERVICE_IMPLEMENTATIONS_USE_IMPL_SUFFIX =
            classes().that().resideInAPackage("..media.service.impl..")
                    .and().areAnnotatedWith(org.springframework.stereotype.Service.class)
                    .should().haveSimpleNameEndingWith("Impl");

    @ArchTest
    static final ArchRule MEDIA_ENTITIES_HAVE_BASE_OR_SHARED_MEDIA_ID =
            classes().that().resideInAPackage("..media.domain..")
                    .and().areAnnotatedWith(Entity.class)
                    .should().beAssignableTo(BaseEntity.class)
                    .orShould(new ArchCondition<JavaClass>("be a versioned detail sharing MediaAsset's primary key") {
                        @Override
                        public void check(JavaClass type, ConditionEvents events) {
                            var fields = type.getFields();
                            boolean shared = fields.stream().anyMatch(field -> field.isAnnotatedWith(MapsId.class)
                                    && field.isAnnotatedWith(OneToOne.class)
                                    && field.getRawType().isEquivalentTo(MediaAsset.class));
                            boolean id = fields.stream().anyMatch(field -> field.isAnnotatedWith(Id.class)
                                    && !field.isAnnotatedWith(jakarta.persistence.GeneratedValue.class));
                            boolean versioned = fields.stream().anyMatch(field -> field.isAnnotatedWith(Version.class));
                            events.add(new SimpleConditionEvent(type, shared && id && versioned,
                                    type.getName() + " must share the media ID and declare a version"));
                        }
                    });
}
