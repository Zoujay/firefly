package firefly.artifact.service;

/**
 * ELF 文件头的识别。
 *
 * <p>Go 默认按本机系统编译，在 macOS 或 Windows 上直接 go build 得到的不是 ELF，传上来也无法
 * 在 Linux 虚拟机上运行。只看前 4 个字节的魔数，不检查 CPU 架构。
 */
public final class ElfHeader {

    /** 判断所需的字节数。 */
    public static final int LENGTH = 4;

    private static final byte[] MAGIC = {0x7F, 'E', 'L', 'F'};

    private ElfHeader() {
    }

    /** head 是文件开头的字节；不足 4 个字节时一定不是 ELF。 */
    public static boolean matches(byte[] head) {
        if (head == null || head.length < LENGTH) {
            return false;
        }
        for (int index = 0; index < LENGTH; index++) {
            if (head[index] != MAGIC[index]) {
                return false;
            }
        }
        return true;
    }
}
