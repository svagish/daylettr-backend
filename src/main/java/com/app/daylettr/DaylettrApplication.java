package com.app.daylettr;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class DaylettrApplication {

	public static void main(String[] args) {
		SpringApplication.run(DaylettrApplication.class, args);
	}

}
