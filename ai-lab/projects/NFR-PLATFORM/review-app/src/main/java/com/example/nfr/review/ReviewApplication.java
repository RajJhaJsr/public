package com.example.nfr.review;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = {"com.example.nfr.core", "com.example.nfr.review"})
public class ReviewApplication {
  public static void main(String[] args) {
    SpringApplication.run(ReviewApplication.class, args);
  }
}
