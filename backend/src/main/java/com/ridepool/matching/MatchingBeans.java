package com.ridepool.matching;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MatchingBeans {

    @Bean
    MatchScorer matchScorer() {
        return new MatchScorer(MatchingConfig.defaults());
    }
}
