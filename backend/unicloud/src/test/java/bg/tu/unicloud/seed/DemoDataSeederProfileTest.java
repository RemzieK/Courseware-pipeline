package bg.tu.unicloud.seed;

import bg.tu.unicloud.repository.CourseRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:no-demo-seeder;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
})
@ActiveProfiles("test")
class DemoDataSeederProfileTest {

    @Autowired
    private CourseRepository courseRepository;

    @Test
    void doesNotSeedDemoCoursesOutsideDemoProfile() {
        assertThat(courseRepository.count()).isZero();
    }
}
