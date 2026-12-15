package firefly.artifact.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ElfHeaderTests {

    @Test
    void recognisesAnElfBinary() {
        // 一个 64 位小端 ELF 文件的开头。
        byte[] elf = {0x7F, 'E', 'L', 'F', 2, 1, 1, 0};

        assertTrue(ElfHeader.matches(elf));
        assertTrue(ElfHeader.matches(new byte[] {0x7F, 'E', 'L', 'F'}));
    }

    /** macOS 上直接 go build 得到的是 Mach-O。 */
    @Test
    void rejectsMachOBinaries() {
        byte[] machO64 = {(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE, 7, 0, 0, 1};
        byte[] machO32 = {(byte) 0xCE, (byte) 0xFA, (byte) 0xED, (byte) 0xFE};
        byte[] universal = {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE};

        assertFalse(ElfHeader.matches(machO64));
        assertFalse(ElfHeader.matches(machO32));
        assertFalse(ElfHeader.matches(universal));
    }

    /** Windows 上直接 go build 得到的是 PE，以 MZ 开头。 */
    @Test
    void rejectsPeBinaries() {
        byte[] pe = {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0};

        assertFalse(ElfHeader.matches(pe));
    }

    @Test
    void rejectsFilesShorterThanFourBytes() {
        assertFalse(ElfHeader.matches(new byte[] {0x7F, 'E', 'L'}));
        assertFalse(ElfHeader.matches(new byte[] {0x7F}));
        assertFalse(ElfHeader.matches(new byte[0]));
        assertFalse(ElfHeader.matches(null));
    }

    @Test
    void rejectsOtherContent() {
        assertFalse(ElfHeader.matches("#!/bin/sh\n".getBytes()));
        // 魔数区分大小写，也不能错位。
        assertFalse(ElfHeader.matches(new byte[] {0x7F, 'e', 'l', 'f'}));
        assertFalse(ElfHeader.matches(new byte[] {0, 0x7F, 'E', 'L', 'F'}));
    }
}
