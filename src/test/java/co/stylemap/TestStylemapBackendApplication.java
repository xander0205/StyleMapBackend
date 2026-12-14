package co.stylemap;

import org.springframework.boot.SpringApplication;

public class TestStylemapBackendApplication {

	public static void main(String[] args) {
		SpringApplication.from(StylemapBackendApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
