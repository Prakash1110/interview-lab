package com.example.interview;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@EnableScheduling
@SpringBootApplication
public class InterviewApplication {
    public static void main(String[] args) {
        SpringApplication.run(InterviewApplication.class, args);
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor feedbackExecutor(@Value("${interview.evaluation.workers:10}") int workers) {
        if (workers < 1 || workers > 10) {
            throw new IllegalArgumentException("interview.evaluation.workers must be between 1 and 10");
        }
        var pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("feedback-");
        pool.setCorePoolSize(workers);
        pool.setMaxPoolSize(workers);
        pool.setQueueCapacity(workers); // At most one additional wave of unclaimed IDs.
        pool.setStrictEarlyShutdown(true);
        return pool;
    }
}
