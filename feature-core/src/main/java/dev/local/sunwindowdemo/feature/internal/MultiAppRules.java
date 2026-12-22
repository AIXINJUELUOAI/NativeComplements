package dev.local.sunwindowdemo.feature.internal;

import java.util.Set;

public final class MultiAppRules {
    private MultiAppRules() {}

    public static long reusable(Set<Long> profiles, Set<Long> occupied) {
        return profiles.stream().filter(serial -> !occupied.contains(serial))
                .mapToLong(Long::longValue).min().orElse(-1);
    }

    public static int firstFreeNumber(Set<Integer> numbers) {
        int number = 2;
        while (numbers.contains(number)) number++;
        return number;
    }
}
