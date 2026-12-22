package com.tvtracker.storage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class RatingAspectsRollbackCompatibilityTest {
    @Autowired
    private ObjectMapper mapper;

    @Test
    void previousModelCanReadRecordsContainingRatingAspects() throws Exception {
        LegacyMovie movie = mapper.readValue("""
                {"title":"Arrival","personalRating":8.5,"ratingAspects":{"story":3}}
                """, LegacyMovie.class);

        assertThat(movie.title).isEqualTo("Arrival");
        assertThat(movie.personalRating).isEqualTo(8.5);
    }

    private static class LegacyMovie {
        public String title;
        public Double personalRating;
    }
}
