package com.tanti.movie_recommendation_system.config;


import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.RestTemplate;

@Configuration
@EnableScheduling
public class KeepAliveConfig {

    private static final Logger log = LoggerFactory.getLogger(KeepAliveConfig.class);
    private final RestTemplate restTemplate = new RestTemplate();
    private static final String URL = "https://cinegraph-raphrag-movie-recommendation.onrender.com/actuator/health";

    @Scheduled(fixedRate = 600000)
    public void keepAlive() {
        try {
            restTemplate.getForObject(URL, String.class);
            log.info("Keep Alive Request Successful");
        }
        catch (Exception e) {
            log.error("Keep Alive Request Failed", e);
        }
    }
}
