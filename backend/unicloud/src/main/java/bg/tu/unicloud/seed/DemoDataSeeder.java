package bg.tu.unicloud.seed;

import bg.tu.unicloud.model.Course;
import bg.tu.unicloud.model.Lesson;
import bg.tu.unicloud.model.Material;
import bg.tu.unicloud.model.MaterialType;
import bg.tu.unicloud.model.MaterialVersion;
import bg.tu.unicloud.model.Module;
import bg.tu.unicloud.model.Role;
import bg.tu.unicloud.model.Tag;
import bg.tu.unicloud.model.User;
import bg.tu.unicloud.repository.CourseRepository;
import bg.tu.unicloud.repository.LessonRepository;
import bg.tu.unicloud.repository.MaterialRepository;
import bg.tu.unicloud.repository.MaterialVersionRepository;
import bg.tu.unicloud.repository.ModuleRepository;
import bg.tu.unicloud.repository.TagRepository;
import bg.tu.unicloud.repository.UserRepository;
import bg.tu.unicloud.storage.StorageService;
import bg.tu.unicloud.storage.StoredFile;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Slf4j
@Component
@Profile("demo")
@RequiredArgsConstructor
public class DemoDataSeeder implements ApplicationRunner {

    private static final String TEACHER_SUBJECT = "usr-teacher-1";
    private static final String TEACHER_EMAIL = "teacher1@tu-sofia.bg";

    private final UserRepository userRepository;
    private final CourseRepository courseRepository;
    private final ModuleRepository moduleRepository;
    private final LessonRepository lessonRepository;
    private final MaterialRepository materialRepository;
    private final MaterialVersionRepository materialVersionRepository;
    private final TagRepository tagRepository;
    private final StorageService storageService;

    @Override
@Transactional
public void run(ApplicationArguments args) {
    User teacher = ensureDemoTeacher();
    int createdCourses = 0;

    for (CourseSeed seed : courseSeeds()) {
        Optional<Course> existingCourse = courseRepository.findByCode(seed.code());

        if (existingCourse.isPresent()) {
            if (!existingCourse.get().getTeacher().getId().equals(teacher.getId())) {
                throw new IllegalStateException(
                        "Demo course code is already assigned to another teacher: " + seed.code());
            }

            log.info("Demo course {} already exists; skipping it", seed.code());
            continue;
        }

        createCourse(seed, teacher);
        createdCourses++;
    }

    ensureLocalTestCourseOffering();

    log.info("Demo data seeding completed; created {} courses", createdCourses);
}

private void ensureLocalTestCourseOffering() {
    Optional<Course> courseOptional = courseRepository.findByCode("CS-102");

    if (courseOptional.isEmpty()) {
        log.info("Local test course CS-102 not found; skipping offering ID assignment");
        return;
    }

    Course course = courseOptional.get();

    if (course.getExternalCourseOfferingId() != null) {
        log.info(
                "Course CS-102 already has external offering ID {}; preserving it",
                course.getExternalCourseOfferingId()
        );
        return;
    }

    Optional<Course> existingOffering =
            courseRepository.findByExternalCourseOfferingId(102L);

    if (existingOffering.isPresent()
            && !existingOffering.get().getId().equals(course.getId())) {
        throw new IllegalStateException(
                "External course offering ID 102 is already assigned to another course"
        );
    }

    course.setExternalCourseOfferingId(102L);
    courseRepository.save(course);

    log.info("Assigned test offering ID 102 to local course CS-102");
}

    private User ensureDemoTeacher() {
        Optional<User> bySubject = userRepository.findByExternalSubject(TEACHER_SUBJECT);
        Optional<User> byEmail = userRepository.findByEmail(TEACHER_EMAIL);
        if (bySubject.isPresent() && byEmail.isPresent()
                && !bySubject.get().getId().equals(byEmail.get().getId())) {
            throw new IllegalStateException("Demo teacher subject and email belong to different users");
        }

        User teacher = bySubject.or(() -> byEmail).orElseGet(() -> userRepository.save(User.builder()
                .externalSubject(TEACHER_SUBJECT)
                .email(TEACHER_EMAIL)
                .fullName("Демо преподавател")
                .role(Role.TEACHER)
                .active(true)
                .build()));

        if (teacher.getRole() != Role.TEACHER) {
            throw new IllegalStateException("Demo teacher identity is already assigned to a non-teacher user");
        }
        if (teacher.getExternalSubject() != null
                && !TEACHER_SUBJECT.equals(teacher.getExternalSubject())) {
            throw new IllegalStateException("Demo teacher email is already linked to a different identity");
        }
        if (teacher.getExternalSubject() == null) {
            teacher.setExternalSubject(TEACHER_SUBJECT);
            teacher = userRepository.save(teacher);
        }
        return teacher;
    }

    private void createCourse(CourseSeed seed, User teacher) {
        Course course = courseRepository.save(Course.builder()
                .code(seed.code())
                .externalCourseOfferingId(seed.externalOfferingId())
                .title(seed.title())
                .discipline(seed.discipline())
                .semester("2026W")
                .description(seed.description())
                .teacher(teacher)
                .build());

        for (int moduleIndex = 0; moduleIndex < seed.modules().size(); moduleIndex++) {
            ModuleSeed moduleSeed = seed.modules().get(moduleIndex);
            Module module = moduleRepository.save(Module.builder()
                    .course(course)
                    .title(moduleSeed.title())
                    .description(moduleSeed.description())
                    .orderIndex(moduleIndex)
                    .build());

            for (int lessonIndex = 0; lessonIndex < moduleSeed.lessons().size(); lessonIndex++) {
                LessonSeed lessonSeed = moduleSeed.lessons().get(lessonIndex);
                Lesson lesson = lessonRepository.save(Lesson.builder()
                        .module(module)
                        .title(lessonSeed.title())
                        .description(lessonSeed.description())
                        .orderIndex(lessonIndex)
                        .build());

                for (MaterialSeed materialSeed : lessonSeed.materials()) {
                    createMaterial(lesson, materialSeed);
                }
            }
        }
    }

    private void createMaterial(Lesson lesson, MaterialSeed seed) {
        Material material = materialRepository.save(Material.builder()
                .lesson(lesson)
                .type(seed.type())
                .title(seed.title())
                .description(seed.description())
                .videoUrl(seed.videoUrl())
                .currentVersion(1)
                .hidden(false)
                .build());

        for (String tagName : seed.tags()) {
            Tag tag = tagRepository.findByName(tagName)
                    .orElseGet(() -> tagRepository.save(Tag.builder().name(tagName).build()));
            material.addTag(tag);
        }
        materialRepository.save(material);

        if (seed.fileName() != null) {
            String subDirectory = "materials/" + material.getId() + "/v1";
            StoredFile storedFile = storageService.store(
                    pdfFile(seed.fileName(), createPdf(seed.documentHeading(), seed.documentSummary())),
                    subDirectory);
            materialVersionRepository.save(MaterialVersion.builder()
                    .material(material)
                    .versionNumber(1)
                    .fileUrl("/api/v1/materials/" + material.getId() + "/file?version=1")
                    .fileName(storedFile.getFileName())
                    .mimeType(storedFile.getMimeType())
                    .fileSizeBytes(storedFile.getFileSizeBytes())
                    .fileHash(storedFile.getFileHash())
                    .storagePath(storedFile.getStoragePath())
                    .uploadedBy(lesson.getModule().getCourse().getTeacher())
                    .build());
        }
    }

    private static MultipartFile pdfFile(String filename, byte[] contents) {
        return new MultipartFile() {
            @Override
            public String getName() {
                return "file";
            }

            @Override
            public String getOriginalFilename() {
                return filename;
            }

            @Override
            public String getContentType() {
                return "application/pdf";
            }

            @Override
            public boolean isEmpty() {
                return contents.length == 0;
            }

            @Override
            public long getSize() {
                return contents.length;
            }

            @Override
            public byte[] getBytes() {
                return contents.clone();
            }

            @Override
            public ByteArrayInputStream getInputStream() {
                return new ByteArrayInputStream(contents);
            }

            @Override
            public void transferTo(File destination) throws IOException {
                Files.write(destination.toPath(), contents);
            }
        };
    }

    private static byte[] createPdf(String heading, String summary) {
        String content = "BT\n"
                + "/F1 20 Tf\n50 740 Td\n(UniCloud Demo Material) Tj\n"
                + "/F1 14 Tf\n0 -35 Td\n(" + escapePdfText(heading) + ") Tj\n"
                + "/F1 11 Tf\n0 -28 Td\n(" + escapePdfText(summary) + ") Tj\n"
                + "0 -28 Td\n(This fictional sample document is provided for product demonstration.) Tj\n"
                + "ET\n";

        List<String> objects = List.of(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                        + "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
                "<< /Length " + content.getBytes(StandardCharsets.US_ASCII).length
                        + " >>\nstream\n" + content + "endstream"
        );

        StringBuilder pdf = new StringBuilder("%PDF-1.4\n");
        List<Integer> offsets = new ArrayList<>();
        for (int index = 0; index < objects.size(); index++) {
            offsets.add(pdf.length());
            pdf.append(index + 1).append(" 0 obj\n")
                    .append(objects.get(index)).append("\nendobj\n");
        }
        int crossReferenceOffset = pdf.length();
        pdf.append("xref\n0 ").append(objects.size() + 1).append("\n")
                .append("0000000000 65535 f \n");
        for (int offset : offsets) {
            pdf.append(String.format("%010d 00000 n \n", offset));
        }
        pdf.append("trailer\n<< /Size ").append(objects.size() + 1)
                .append(" /Root 1 0 R >>\nstartxref\n")
                .append(crossReferenceOffset).append("\n%%EOF\n");
        return pdf.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static String escapePdfText(String text) {
        String asciiText = text.replaceAll("[^\\x20-\\x7E]", "?");
        return asciiText.replace("\\", "\\\\")
                .replace("(", "\\(")
                .replace(")", "\\)");
    }

    private static List<CourseSeed> courseSeeds() {
        return List.of(
                new CourseSeed("DEMO-CLOUD-2026W", 101L, "Облачни технологии",
                        "Информатика", "Основи на облачната инфраструктура, контейнерите и надеждните услуги.",
                        List.of(
                                new ModuleSeed("Облачни основи", "Модели и основни услуги в облака.",
                                        List.of(new LessonSeed("Модели на облачни услуги",
                                                "IaaS, PaaS и SaaS с практически примери.",
                                                List.of(
                                                        new MaterialSeed(MaterialType.NOTES, "Конспект: облачни модели",
                                                                "Основни понятия и сравнение на облачните модели.",
                                                                null, List.of("cloud", "basics"),
                                                                "cloud-models-notes.pdf",
                                                                "Cloud service models",
                                                                "Infrastructure, platform, and software as a service."),
                                                        new MaterialSeed(MaterialType.VIDEO_LINK,
                                                                "Видео: въведение в облачните технологии",
                                                                "Кратък видео ресурс за основните понятия.",
                                                                "https://www.youtube.com/@GoogleCloudTech",
                                                                List.of("cloud", "video"), null, null, null),
                                                        new MaterialSeed(MaterialType.PRESENTATION,
                                                                "Презентация: облачна инфраструктура",
                                                                "Въведение в регионите, зоните и виртуалните мрежи.",
                                                                null, List.of("cloud", "infrastructure"),
                                                                "cloud-infrastructure.pdf",
                                                                "Cloud infrastructure",
                                                                "Regions, availability zones, and virtual networks.")
                                                )))),
                                new ModuleSeed("Контейнери и приложения", "Пакетиране и внедряване на услуги.",
                                        List.of(new LessonSeed("Контейнери и оркестрация",
                                                "Образи, контейнери и базови практики за оркестрация.",
                                                List.of(
                                                        new MaterialSeed(MaterialType.ASSIGNMENT,
                                                                "Задача: внедряване на контейнеризирана услуга",
                                                                "Опишете конфигурацията и проверките за готовност.",
                                                                null, List.of("containers", "assignment"),
                                                                "container-assignment.pdf",
                                                                "Container deployment assignment",
                                                                "Design a container deployment with health checks."),
                                                        new MaterialSeed(MaterialType.LITERATURE,
                                                                "Литература: надеждни облачни системи",
                                                                "Допълнителен материал за устойчивост и наблюдаемост.",
                                                                null, List.of("reliability", "reading"),
                                                                "cloud-reliability-reading.pdf",
                                                                "Reliable cloud systems",
                                                                "Availability, observability, and graceful recovery.")
                                                ))))
                        )),
                new CourseSeed("DEMO-JAVA-2026W", 205L, "Java и Spring Boot",
                        "Софтуерно инженерство", "Разработка на типизирани backend услуги с Java 21 и Spring Boot.",
                        List.of(
                                new ModuleSeed("Java 21", "Езикови конструкции и съвременни API.",
                                        List.of(new LessonSeed("Основи на Java 21",
                                                "Колекции, записи, обработка на грешки и структура на приложение.",
                                                List.of(
                                                        new MaterialSeed(MaterialType.NOTES, "Конспект: Java 21",
                                                                "Ключови езикови особености с кратки примери.",
                                                                null, List.of("java", "basics"),
                                                                "java-21-notes.pdf",
                                                                "Java 21 essentials",
                                                                "Types, collections, records, and error handling."),
                                                        new MaterialSeed(MaterialType.ASSIGNMENT,
                                                                "Задача: валидиране на входни данни",
                                                                "Реализирайте валидиране и ясни съобщения за грешки.",
                                                                null, List.of("java", "assignment"),
                                                                "java-validation-assignment.pdf",
                                                                "Input validation assignment",
                                                                "Implement validation and clear error responses.")
                                                )))),
                                new ModuleSeed("Spring Boot API", "REST услуги и работа с база данни.",
                                        List.of(new LessonSeed("Слоеста архитектура",
                                                "Контролери, услуги, хранилища и интеграционни тестове.",
                                                List.of(
                                                        new MaterialSeed(MaterialType.PRESENTATION,
                                                                "Презентация: Spring Boot REST API",
                                                                "Структура на REST услуга и основни слоеве.",
                                                                null, List.of("spring", "rest"),
                                                                "spring-boot-api.pdf",
                                                                "Spring Boot REST APIs",
                                                                "Controllers, services, repositories, and API contracts."),
                                                        new MaterialSeed(MaterialType.VIDEO_LINK,
                                                                "Видео: изграждане на Spring Boot API",
                                                                "Официален видео канал за Spring разработка.",
                                                                "https://www.youtube.com/@SpringSourceDev",
                                                                List.of("spring", "video"), null, null, null)
                                                ))))
                        )),
                new CourseSeed("DEMO-DATA-2026W", 306L, "Бази данни и PostgreSQL",
                        "Информационни системи", "Релационен модел, SQL заявки и индексиране в PostgreSQL.",
                        List.of(
                                new ModuleSeed("Релационен модел", "Схеми, връзки и ограничения.",
                                        List.of(new LessonSeed("SQL и релации",
                                                "Проектиране на таблици и свързване на данни.",
                                                List.of(
                                                        new MaterialSeed(MaterialType.NOTES, "Конспект: релационен модел",
                                                                "Ключове, зависимости и нормализация.",
                                                                null, List.of("database", "sql"),
                                                                "relational-model-notes.pdf",
                                                                "Relational data models",
                                                                "Keys, relationships, and normalization."),
                                                        new MaterialSeed(MaterialType.LITERATURE,
                                                                "Литература: SQL справочник",
                                                                "Допълнително четиво за SQL и релационни заявки.",
                                                                null, List.of("sql", "reading"),
                                                                "sql-reference-reading.pdf",
                                                                "SQL reference",
                                                                "Relational queries, joins, and constraints.")
                                                )))),
                                new ModuleSeed("PostgreSQL", "Заявки и производителност.",
                                        List.of(new LessonSeed("Индекси и планове за изпълнение",
                                                "Практики за анализ и оптимизация на заявки.",
                                                List.of(
                                                        new MaterialSeed(MaterialType.PRESENTATION,
                                                                "Презентация: индекси в PostgreSQL",
                                                                "B-tree, GIN и анализ на планове за изпълнение.",
                                                                null, List.of("postgresql", "performance"),
                                                                "postgresql-indexes.pdf",
                                                                "PostgreSQL indexes",
                                                                "B-tree and GIN indexes with query plan analysis."),
                                                        new MaterialSeed(MaterialType.ASSIGNMENT,
                                                                "Задача: оптимизация на SQL заявка",
                                                                "Използвайте EXPLAIN ANALYZE и обосновете подобрението.",
                                                                null, List.of("postgresql", "assignment"),
                                                                "query-optimization-assignment.pdf",
                                                                "Query optimization assignment",
                                                                "Use EXPLAIN ANALYZE to improve a sample query.")
                                                ))))
                        ))
        );
    }

    private record CourseSeed(String code, Long externalOfferingId, String title, String discipline,
                              String description, List<ModuleSeed> modules) {
    }

    private record ModuleSeed(String title, String description, List<LessonSeed> lessons) {
    }

    private record LessonSeed(String title, String description, List<MaterialSeed> materials) {
    }

    private record MaterialSeed(MaterialType type, String title, String description, String videoUrl,
                                List<String> tags, String fileName, String documentHeading,
                                String documentSummary) {
    }
}
