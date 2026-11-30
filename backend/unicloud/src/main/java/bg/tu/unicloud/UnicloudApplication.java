package bg.tu.unicloud;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class UnicloudApplication {

	public static void main(String[] args) {
		SpringApplication.run(UnicloudApplication.class, args);
	}

}
