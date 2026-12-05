package com.marwadi.smartaccidentdetection.data.model

import org.junit.Assert.*
import org.junit.Test

class PhoneNumbersTest {
    @Test fun indianNumbersDefaultTo91() {
        assertEquals("+919876543210", PhoneNumbers.normalize("98765 43210"))
        assertEquals("+919876543210", PhoneNumbers.normalize("09876543210"))
        assertEquals("+919876543210", PhoneNumbers.normalize("+91 98765-43210"))
        assertEquals("+919876543210", PhoneNumbers.normalize("919876543210"))
    }
    @Test fun preservesExplicitInternationalCode() {
        assertEquals("+447700900123", PhoneNumbers.normalize("+44 7700 900123"))
        assertEquals("+447700900123", PhoneNumbers.normalize("00447700900123"))
    }
    @Test fun rejectsShortMalformedAndIncompleteNumbers() {
        listOf("", "+91", "108", "+910123456789", "++919876543210", "9876543210;108", "+1234567890123456").forEach {
            assertNull(it, PhoneNumbers.normalize(it))
        }
    }
}
