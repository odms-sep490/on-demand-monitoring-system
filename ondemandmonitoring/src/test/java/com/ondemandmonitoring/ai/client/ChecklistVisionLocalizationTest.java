package com.ondemandmonitoring.ai.client;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class ChecklistVisionLocalizationTest {
    private static final Pattern VIETNAMESE = Pattern.compile(
            "[ăâđêôơưàáảãạằắẳẵặầấẩẫậèéẻẽẹềếểễệìíỉĩịòóỏõọồốổỗộờớởỡợùúủũụừứửữựỳýỷỹỵ]",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    @ParameterizedTest(name = "OpenRouter response language={0}")
    @ValueSource(strings = {"vi", "en"})
    void preservesLocalizedLabelAndObservationWithoutChangingCriterion(String language) throws Exception {
        var original = new ChecklistImageVisionClient.CriterionInput("RED_CIRCLE", "Red circle",
                "A large red circle is visible on a white background.");
        var criteria = List.of(original);
        byte[] jpeg = jpeg();
        try (var router = new OpenRouterFixture()) {
            var client = router.client;
            boolean vi = language.equals("vi");
            router.respond(original.instruction(), original.code(), vi ? "Hình tròn đỏ" : original.label(), "MATCH",
                    vi ? "Có hình tròn đỏ trên nền trắng." : "A red circle is visible on white.");
            var findings = client.assess(jpeg, language, criteria);
            assertEquals(java.util.Set.of("RED_CIRCLE"), findings.keySet());
            var finding = findings.get("RED_CIRCLE");
            assertAll(
                    () -> assertEquals(ChecklistImageVisionClient.Verdict.MATCH, finding.verdict()),
                    () -> assertLocalized(finding.label(), language, 300),
                    () -> assertLocalized(finding.observation(), language, 400),
                    () -> assertTrue(fold(finding.label()).contains("vi".equals(language) ? "do" : "red"),
                            "Label must describe the visible red shape"),
                    () -> assertTrue(fold(finding.observation()).contains("vi".equals(language) ? "do" : "red"),
                            "Observation must describe the image, not merely acknowledge the task"));
            assertEquals("Red circle", original.label());
            assertEquals("A large red circle is visible on a white background.", original.instruction());

        }
    }

    private static String ascii(String text) {
        return text.chars().mapToObj(c -> c > 127 ? String.format("\\u%04x", c) : Character.toString(c))
                .collect(java.util.stream.Collectors.joining());
    }

    private static void assertLocalized(String text, String language, int maxLength) {
        assertNotNull(text);
        assertFalse(text.isBlank());
        assertTrue(text.length() <= maxLength);
        assertFalse(text.chars().anyMatch(Character::isISOControl));
        assertFalse(text.codePoints().filter(Character::isLetter)
                        .anyMatch(c -> Character.UnicodeScript.of(c) != Character.UnicodeScript.LATIN),
                "Unexpected non-Latin script in " + language + " text: " + ascii(text));
        assertEquals("vi".equals(language), VIETNAMESE.matcher(text).find(),
                "Expected " + language + " text, received: " + text);
    }

    private static String fold(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .replace('đ', 'd').replace('Đ', 'D').toLowerCase(Locale.ROOT);
    }

    private static byte[] jpeg() throws Exception {
        var image = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, 256, 256);
            graphics.setColor(Color.RED);
            graphics.fillOval(48, 48, 160, 160);
        } finally {
            graphics.dispose();
        }
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpeg", output));
        return output.toByteArray();
    }
}
