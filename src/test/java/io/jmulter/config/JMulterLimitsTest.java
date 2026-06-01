package io.jmulter.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JMulterLimitsTest {

    @Test
    void builderAppliesDefaults() {
        var limits = JMulterLimits.builder().build();
        assertEquals(JMulterLimits.UNLIMITED, limits.fileSizeLimit());
        assertEquals(JMulterLimits.UNLIMITED_COUNT, limits.maxFiles());
        assertEquals(JMulterLimits.UNLIMITED_COUNT, limits.maxFields());
        assertEquals(1024L * 1024L, limits.fieldSizeLimit());
        assertEquals(100, limits.fieldNameSizeLimit());
        assertEquals(16 * 1024, limits.maxHeaderSize());
    }

    @Test
    void builderOverridesValues() {
        var limits = JMulterLimits.builder()
                .fileSizeLimit(2048)
                .maxFiles(3)
                .maxFields(10)
                .fieldSizeLimit(512)
                .fieldNameSizeLimit(50)
                .maxParts(20)
                .maxHeaderSize(4096)
                .maxRequestSize(1_000_000)
                .build();

        assertEquals(2048, limits.fileSizeLimit());
        assertEquals(3, limits.maxFiles());
        assertEquals(10, limits.maxFields());
        assertEquals(512, limits.fieldSizeLimit());
        assertEquals(50, limits.fieldNameSizeLimit());
        assertEquals(20, limits.maxParts());
        assertEquals(4096, limits.maxHeaderSize());
        assertEquals(1_000_000, limits.maxRequestSize());
    }

    @Test
    void unlimitedFactoryIsPermissive() {
        var limits = JMulterLimits.unlimited();
        assertEquals(JMulterLimits.UNLIMITED, limits.fileSizeLimit());
        assertEquals(JMulterLimits.UNLIMITED_COUNT, limits.maxFiles());
    }

    @Test
    void rejectsNegativeFileSizeLimit() {
        assertThrows(IllegalArgumentException.class,
                () -> JMulterLimits.builder().fileSizeLimit(-1).build());
    }

    @Test
    void rejectsNonPositiveHeaderSize() {
        assertThrows(IllegalArgumentException.class,
                () -> JMulterLimits.builder().maxHeaderSize(0).build());
    }

    @Test
    void rejectsNegativeMaxFiles() {
        assertThrows(IllegalArgumentException.class,
                () -> JMulterLimits.builder().maxFiles(-5).build());
    }
}
