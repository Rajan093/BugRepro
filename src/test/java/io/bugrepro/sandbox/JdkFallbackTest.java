package io.bugrepro.sandbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JdkFallbackTest {

    @Test
    void recognisesJdkTooOldFailures() {
        assertTrue(ProjectPreparer.jdkTooOld("Unrecognized option: --add-exports\nError: Could not create the Java Virtual Machine."));
        assertTrue(ProjectPreparer.jdkTooOld("[ERROR] error: release version 17 not supported"));
        assertTrue(ProjectPreparer.jdkTooOld("[ERROR] Fatal error compiling: invalid target release: 11"));
        assertTrue(ProjectPreparer.jdkTooOld("class file has been compiled by a more recent version of the Java Runtime"));
    }

    @Test
    void ignoresOrdinaryBuildFailures() {
        assertFalse(ProjectPreparer.jdkTooOld("[ERROR] Failed to execute goal on project x: Could not resolve dependencies"));
        assertFalse(ProjectPreparer.jdkTooOld("error: cannot find symbol\n  symbol: class Foo"));
        assertFalse(ProjectPreparer.jdkTooOld(null));
    }

    @Test
    void sandboxJdksAreOrdered() {
        assertArrayEquals(new int[] {8, 11, 17, 21}, ProjectPreparer.JDKS);
        assertEquals(8, ProjectPreparer.pickJdk(6));
        assertEquals(17, ProjectPreparer.pickJdk(13));
    }
}
