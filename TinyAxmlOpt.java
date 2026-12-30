import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Post-processes binary AndroidManifest.xml (AXML):
 * 1) Converts pure-ASCII UTF-16LE string pool to UTF-8 (flag 0x0100), safe on API 26+.
 * 2) Zeroes all ResXMLTree_node.lineNumber fields to improve DEFLATE compression.
 */
public class TinyAxmlOpt {
    private static final int RES_XML_TYPE = 0x0003;
    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int UTF8_FLAG = 0x0100;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: TinyAxmlOpt <in.xml> <out.xml>");
            System.exit(1);
        }
        byte[] data = Files.readAllBytes(Paths.get(args[0]));
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);

        int fileType = buf.getShort(0) & 0xFFFF;
        int fileHdrSize = buf.getShort(2) & 0xFFFF;
        if (fileType != RES_XML_TYPE) throw new IllegalArgumentException("Not AXML");

        int spOff = fileHdrSize;
        int spType = buf.getShort(spOff) & 0xFFFF;
        int spHdrSize = buf.getShort(spOff + 2) & 0xFFFF;
        int spSize = buf.getInt(spOff + 4);
        if (spType != RES_STRING_POOL_TYPE) throw new IllegalArgumentException("Expected string pool");

        int stringCount = buf.getInt(spOff + 8);
        int styleCount = buf.getInt(spOff + 12);
        int flags = buf.getInt(spOff + 16);
        int stringsStart = buf.getInt(spOff + 20);
        int stylesStart = buf.getInt(spOff + 24);

        byte[] newPool;
        if ((flags & UTF8_FLAG) == 0 && styleCount == 0 && spHdrSize == 28) {
            // Read all UTF-16LE strings
            String[] strs = new String[stringCount];
            boolean allAscii = true;
            for (int i = 0; i < stringCount; i++) {
                int off = spOff + stringsStart + buf.getInt(spOff + spHdrSize + i * 4);
                int len = buf.getShort(off) & 0xFFFF;
                if ((len & 0x8000) != 0) { allAscii = false; break; }
                StringBuilder sb = new StringBuilder(len);
                for (int j = 0; j < len; j++) {
                    char ch = (char) (buf.getShort(off + 2 + j * 2) & 0xFFFF);
                    if (ch >= 0x80) { allAscii = false; break; }
                    sb.append(ch);
                }
                if (!allAscii) break;
                strs[i] = sb.toString();
            }

            if (allAscii) {
                ByteArrayOutputStream strBytes = new ByteArrayOutputStream();
                int[] newOffsets = new int[stringCount];
                for (int i = 0; i < stringCount; i++) {
                    newOffsets[i] = strBytes.size();
                    byte[] b = strs[i].getBytes(StandardCharsets.UTF_8);
                    writeU8Len(strBytes, strs[i].length());
                    writeU8Len(strBytes, b.length);
                    strBytes.write(b, 0, b.length);
                    strBytes.write(0);
                }
                // Pad string data to 4-byte boundary
                while ((strBytes.size() & 3) != 0) strBytes.write(0);
                byte[] sData = strBytes.toByteArray();

                int newStringsStart = spHdrSize + stringCount * 4;
                int newSpSize = newStringsStart + sData.length;
                ByteBuffer outSp = ByteBuffer.allocate(newSpSize).order(ByteOrder.LITTLE_ENDIAN);
                outSp.putShort((short) RES_STRING_POOL_TYPE);
                outSp.putShort((short) spHdrSize);
                outSp.putInt(newSpSize);
                outSp.putInt(stringCount);
                outSp.putInt(0); // styleCount
                outSp.putInt(flags | UTF8_FLAG);
                outSp.putInt(newStringsStart);
                outSp.putInt(0); // stylesStart
                for (int o : newOffsets) outSp.putInt(o);
                outSp.put(sData);
                newPool = outSp.array();
            } else {
                newPool = Arrays.copyOfRange(data, spOff, spOff + spSize);
            }
        } else {
            newPool = Arrays.copyOfRange(data, spOff, spOff + spSize);
        }

        // Copy tail (resource map + XML nodes) and zero every XML node's lineNumber
        byte[] tail = Arrays.copyOfRange(data, spOff + spSize, data.length);
        ByteBuffer tb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 0;
        while (pos + 8 <= tail.length) {
            int cType = tb.getShort(pos) & 0xFFFF;
            int cHdr = tb.getShort(pos + 2) & 0xFFFF;
            int cSize = tb.getInt(pos + 4);
            if (cSize < 8 || pos + cSize > tail.length) break;
            if (cType >= 0x0100 && cType <= 0x0104 && cHdr >= 16) {
                tb.putInt(pos + 8, 0); // zero lineNumber
            }
            pos += cSize;
        }

        int totalSize = fileHdrSize + newPool.length + tail.length;
        ByteBuffer out = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        out.put(data, 0, fileHdrSize);
        out.putInt(4, totalSize);
        out.position(fileHdrSize);
        out.put(newPool);
        out.put(tail);

        Files.write(Paths.get(args[1]), out.array());
        System.out.println("AXML opt: " + data.length + "B -> " + totalSize + "B");
    }

    private static void writeU8Len(ByteArrayOutputStream out, int len) {
        if (len >= 0x80) {
            out.write(0x80 | (len >> 8));
            out.write(len & 0xFF);
        } else {
            out.write(len);
        }
    }
}
