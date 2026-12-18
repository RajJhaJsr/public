package com.example.paymentai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class PaymentAiApplication {
    public static void main(String[] args) { SpringApplication.run(PaymentAiApplication.class, args); }
}
