package dev.local.sunwindowdemo.feature.runtime;

import java.util.regex.Pattern;

/** Common canonical form for local contacts, incoming calls and numeric SMS senders. */
public final class PhoneNumbers {
    private PhoneNumbers() {}
    private static final Pattern HIDDEN = Pattern.compile("-[0-9]+");
    private static final Pattern DIVIDERS = Pattern.compile("[\\s()（）-]");
    private static final Pattern MOBILE = Pattern.compile("1[3-9][0-9]{9}");
    private static final Pattern NUMBER = Pattern.compile("\\+?[0-9]+");

    public static String normalizeNumber(String number) {
        if (number == null || HIDDEN.matcher(number.trim()).matches()) return "";
        String value = DIVIDERS.matcher(number).replaceAll("");
        if (value.startsWith("00")) value = "+" + value.substring(2);
        if (MOBILE.matcher(value).matches()) value = "+86" + value;
        return value.length() <= 64 && NUMBER.matcher(value).matches() ? value : "";
    }

    public static String localNumber(String number) {
        if (number.startsWith("+86")) return number.substring(3);
        if (number.startsWith("0086")) return number.substring(4);
        return number;
    }
}
