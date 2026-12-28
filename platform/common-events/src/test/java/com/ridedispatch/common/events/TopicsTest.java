package com.ridedispatch.common.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class TopicsTest {

    @Test
    void deadLetterTopicAppendsSuffix() {
        assertThat(Topics.deadLetterOf(Topics.TRIP_EVENTS)).isEqualTo("trip.events.v1.DLT");
    }

    @Test
    void deadLetterRejectsBlankAndAlreadyDeadLetterTopics() {
        assertThatIllegalArgumentException().isThrownBy(() -> Topics.deadLetterOf(" "));
        assertThatIllegalArgumentException().isThrownBy(() -> Topics.deadLetterOf("trip.events.v1.DLT"));
    }

    @Test
    void everyPublicTopicIsVersionedAndUnique() throws IllegalAccessException {
        List<String> topics = publicTopicNames();
        assertThat(topics).isNotEmpty().doesNotHaveDuplicates().allMatch(t -> t.matches("[a-z]+(\\.[a-z]+)*\\.v[1-9][0-9]*"));
    }

    private static List<String> publicTopicNames() throws IllegalAccessException {
        Field[] fields = Arrays.stream(Topics.class.getDeclaredFields())
                .filter(f -> Modifier.isPublic(f.getModifiers()) && Modifier.isStatic(f.getModifiers()))
                .toArray(Field[]::new);
        String[] names = new String[fields.length];
        for (int i = 0; i < fields.length; i++) {
            names[i] = (String) fields[i].get(null);
        }
        return List.of(names);
    }
}
