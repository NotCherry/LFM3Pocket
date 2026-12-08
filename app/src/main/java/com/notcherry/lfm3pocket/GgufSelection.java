package com.notcherry.lfm3pocket;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.*;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.regex.*;

/** Bounded preflight only. Native loading remains authoritative for tensors and runtime support. */
public final class GgufSelection {
    private static final long HEADER_LIMIT = 64L * 1024 * 1024;
    private static final Pattern FAMILY = Pattern.compile("(?i)lfm3[- _]?(omni|vl|audio)[- _]?(\\d+(?:\\.\\d+)?b)");
    private GgufSelection() {}

    /** Lightweight parsed GGUF summary used for model/projector library metadata and auto-matching. */
    public static final class MetadataSummary {
        public final String architecture;
        public final String familyId;
        public final String familyLabel;
        public final long embeddingDim;
        public final boolean hasVision;
        public final boolean hasAudio;

        public MetadataSummary(String architecture, String familyId, String familyLabel,
                               long embeddingDim, boolean hasVision, boolean hasAudio) {
            this.architecture = architecture == null ? "" : architecture;
            this.familyId = familyId == null ? "" : familyId;
            this.familyLabel = familyLabel == null ? "" : familyLabel;
            this.embeddingDim = embeddingDim;
            this.hasVision = hasVision;
            this.hasAudio = hasAudio;
        }
    }

    public static MetadataSummary inspectSummary(File file) throws IOException {
        try (FileChannel channel = openReadOnlyChannel(file)) {
            return inspectSummary(channel);
        }
    }

    public static MetadataSummary inspectSummary(FileChannel channel) throws IOException {
        return summaryFromMetadata(inspect(channel));
    }

    private static MetadataSummary summaryFromMetadata(Map<String, Object> metadata) {
        String arch = strMeta(metadata, "general.architecture");
        String familyId = identity(metadata);
        String familyLabel = buildFamilyLabel(metadata, familyId);
        long dim = 0L;
        if ("lfm3".equals(arch)) {
            dim = longMeta(metadata, "lfm3.embedding_length");
        } else if ("clip".equals(arch)) {
            dim = longMeta(metadata, "clip.vision.projection_dim");
            if (dim <= 0L) dim = longMeta(metadata, "clip.audio.projection_dim");
        }
        boolean vision = "lfm3vl".equals(metadata.get("clip.vision.projector_type"));
        boolean audio = "lfm3a".equals(metadata.get("clip.audio.projector_type"));
        return new MetadataSummary(arch, familyId, familyLabel, dim, vision, audio);
    }

    public static boolean isCompatible(MetadataSummary model, MetadataSummary projector) {
        if (model == null || projector == null) return false;
        if (!"lfm3".equals(model.architecture) || !"clip".equals(projector.architecture)) return false;
        if (!projector.hasVision && !projector.hasAudio) return false;
        return isCompatible(model.familyId, model.embeddingDim, projector.familyId, projector.embeddingDim);
    }

    public static boolean isCompatible(String modelFamilyId, long modelDim,
                                       String projectorFamilyId, long projectorDim) {
        if (modelFamilyId == null || modelFamilyId.isEmpty()) return false;
        if (projectorFamilyId == null || projectorFamilyId.isEmpty()) return false;
        if (!modelFamilyId.equals(projectorFamilyId)) return false;
        return modelDim <= 0L || projectorDim <= 0L || modelDim == projectorDim;
    }

    private static String strMeta(Map<String, Object> metadata, String key) {
        Object val = metadata.get(key);
        return val instanceof String ? ((String) val).trim() : "";
    }

    private static long longMeta(Map<String, Object> metadata, String key) {
        Object val = metadata.get(key);
        return val instanceof Number ? ((Number) val).longValue() : 0L;
    }

    private static String buildFamilyLabel(Map<String, Object> metadata, String familyId) {
        if (!familyId.isEmpty()) {
            Matcher m = Pattern.compile("^(omni|vl|audio)(\\d+(?:\\.\\d+)?b)$").matcher(familyId);
            if (m.matches()) {
                String tag = m.group(1);
                String niceTag = "vl".equals(tag) ? "VL" : ("omni".equals(tag) ? "Omni" : "Audio");
                return "LFM3-" + niceTag + " " + m.group(2).toUpperCase(Locale.ROOT);
            }
        }
        String basename = strMeta(metadata, "general.basename");
        String sizeLabel = strMeta(metadata, "general.size_label");
        if (!basename.isEmpty() && !sizeLabel.isEmpty()) return basename + " " + sizeLabel;
        if (!basename.isEmpty()) return basename;
        return strMeta(metadata, "general.name");
    }

    public static void validate(File model, File projector) throws IOException {
        try (FileChannel modelCh = openReadOnlyChannel(model)) {
            if (projector == null) {
                validate(modelCh, null);
                return;
            }
            try (FileChannel projCh = openReadOnlyChannel(projector)) {
                validate(modelCh, projCh);
            }
        }
    }

    public static void validate(FileChannel model, FileChannel projector) throws IOException {
        Map<String, Object> text = inspect(model);
        Map<String, Object> media = projector == null ? null : inspect(projector);
        validateMetadata(text, media);
    }

    private static void validateMetadata(Map<String, Object> text, Map<String, Object> media) throws IOException {
        if (!"lfm3".equals(text.get("general.architecture")))
            throw new IOException("Select an LFM3 language model, not a projector or another architecture");
        if (media == null) return; // Text-only use is explicit, with no modality claims.
        if (!"clip".equals(media.get("general.architecture")))
            throw new IOException("Select a multimodal projector, not a language model");
        String identity = identity(text);
        if (identity.isEmpty() || !identity.equals(identity(media)))
            throw new IOException("Cannot verify matching model/projector family and size from GGUF metadata");
        boolean supported = "lfm3vl".equals(media.get("clip.vision.projector_type"))
                || "lfm3a".equals(media.get("clip.audio.projector_type"));
        if (!supported) throw new IOException("Projector is not an LFM3 input projector");
        Object embedding = text.get("lfm3.embedding_length");
        if (!(embedding instanceof Number) || ((Number) embedding).longValue() <= 0)
            throw new IOException("Missing model embedding dimension");
        for (String key : new String[]{"clip.vision.projection_dim", "clip.audio.projection_dim"}) {
            Object dimension = media.get(key);
            if (dimension instanceof Number && ((Number) dimension).longValue() != ((Number) embedding).longValue())
                throw new IOException("Projector output dimension does not match the language model");
        }
    }

    private static String identity(Map<String,Object> metadata) {
        String candidate = metadata.getOrDefault("general.basename", "") + "-"
                + metadata.getOrDefault("general.size_label", "") + " "
                + metadata.getOrDefault("general.name", "") + " "
                + metadata.getOrDefault("general.base_model.0.name", "");
        Matcher match = FAMILY.matcher(candidate);
        return match.find() ? (match.group(1) + match.group(2)).toLowerCase(Locale.ROOT) : "";
    }

    private static FileChannel openReadOnlyChannel(File file) throws IOException {
        if (file == null || !file.isFile()) {
            throw new IOException("Selected GGUF is missing or unreadable");
        }
        return FileChannel.open(file.toPath(), StandardOpenOption.READ);
    }

    static Map<String, Object> inspect(File file) throws IOException {
        try (FileChannel channel = openReadOnlyChannel(file)) {
            return inspect(channel);
        }
    }

    static Map<String, Object> inspect(FileChannel channel) throws IOException {
        if (channel == null) throw new IOException("Selected GGUF is missing or unreadable");
        ChannelReader input = new ChannelReader(channel);
        try {
            if (input.readIntBE() != 0x47475546 /* ui-tokens: allow */) throw new IOException("Not a GGUF file");
            long version = u32(input);
            if (version != 2 && version != 3) throw new IOException("Unsupported GGUF version");
            long tensors = bounded(u64(input),100000,"tensor count");
            long entries = bounded(u64(input),100000,"metadata count");
            if (tensors == 0) throw new IOException("GGUF contains no model tensors");
            Map<String,Object> metadata = new HashMap<>();
            Set<String> keys = new HashSet<>();
            for (long index=0;index<entries;index++) {
                String key = string(input,1024);
                if (!keys.add(key)) throw new IOException("Duplicate GGUF metadata key");
                int type = (int)u32(input);
                boolean keep = key.equals("general.architecture") || key.equals("general.name")
                        || key.equals("general.basename") || key.equals("general.size_label")
                        || key.equals("general.base_model.0.name") || key.equals("general.alignment")
                        || key.equals("lfm3.embedding_length") || key.startsWith("clip.");
                Object value = value(input,type,keep);
                if (keep) metadata.put(key,value);
                headerBound(input);
            }
            long maxEnd = 0;
            long alignment = metadata.get("general.alignment") instanceof Number
                    ? ((Number)metadata.get("general.alignment")).longValue() : 32;
            if (alignment <= 0 || alignment > 4096 || (alignment & (alignment-1)) != 0)
                throw new IOException("Invalid GGUF tensor alignment");
            for (long index=0;index<tensors;index++) {
                string(input,1024);
                long dimensions = bounded(u32(input),4,"tensor dimensions");
                if (dimensions == 0) throw new IOException("Empty tensor shape");
                long elements = 1;
                for(long d=0;d<dimensions;d++) {
                    long n=u64(input);
                    if(n <= 0 || elements > Long.MAX_VALUE/n) throw new IOException("Invalid tensor shape");
                    elements *= n;
                }
                long type=u32(input);
                long offset=u64(input);
                if(offset < 0 || offset % alignment != 0) throw new IOException("Invalid tensor offset");
                // Check complete extents for common LFM3 quantizations; native validates all remaining types.
                int block=1, bytes;
                switch((int)type) {
                    case 0: bytes=4; break;
                    case 1: case 30: bytes=2; break;
                    case 2: block=32;bytes=18;break;
                    case 3: block=32;bytes=20;break;
                    case 6: block=32;bytes=22;break;
                    case 7: block=32;bytes=24;break;
                    case 8: block=32;bytes=34;break;
                    case 10: block=256;bytes=84;break;
                    case 11: block=256;bytes=110;break;
                    case 12: block=256;bytes=144;break;
                    case 13: block=256;bytes=176;break;
                    case 14: block=256;bytes=210;break;
                    default: bytes=1; elements=1; break;
                }
                if(elements % block != 0 || elements/block > (Long.MAX_VALUE-offset)/bytes)
                    throw new IOException("Invalid tensor extent");
                maxEnd=Math.max(maxEnd,offset+elements/block*bytes);
                headerBound(input);
            }
            long dataStart=(input.filePointer()+alignment-1)/alignment*alignment;
            if(dataStart > input.length() || maxEnd > input.length()-dataStart)
                throw new IOException("GGUF tensor data is truncated");
            return metadata;
        } catch(EOFException e) { throw new IOException("GGUF header is truncated",e); }
    }
    private static Object value(ChannelReader f,int type,boolean keep) throws IOException {
        switch(type) {
            case 0: return f.readUnsignedByte();
            case 1: return f.readByte();
            case 2: return f.readUnsignedShortLE();
            case 3: return f.readShortLE();
            case 4: return u32(f);
            case 5: return (int)u32(f);
            case 6: return Float.intBitsToFloat((int)u32(f));
            case 7:
                int b=f.readUnsignedByte(); if(b>1) throw new IOException("Invalid GGUF boolean"); return b==1;
            case 8:
                if(keep) return string(f,4096);
                skip(f,bounded(u64(f),HEADER_LIMIT,"string length")); return null;
            case 9:
                int elementType=(int)u32(f);
                if(elementType<0 || elementType>12 || elementType==9) throw new IOException("Invalid GGUF array type");
                long count=bounded(u64(f),1000000,"array length");
                for(long i=0;i<count;i++) { value(f,elementType,false); headerBound(f); }
                return null;
            case 10: case 11: return u64(f);
            case 12: return Double.longBitsToDouble(u64(f));
            default: throw new IOException("Unknown GGUF metadata type");
        }
    }
    private static String string(ChannelReader f,long limit) throws IOException {
        int n=(int)bounded(u64(f),limit,"string length");
        byte[] bytes=new byte[n]; f.readFully(bytes);
        try { return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString(); }
        catch(CharacterCodingException e) { throw new IOException("Invalid UTF-8 metadata",e); }
    }
    private static void skip(ChannelReader f,long n) throws IOException {
        if(n < 0 || n > f.length() - f.filePointer()) throw new EOFException();
        f.seek(f.filePointer() + n);
    }
    private static long bounded(long n,long limit,String what) throws IOException {
        if(n<0 || n>limit) throw new IOException("Invalid or excessive GGUF "+what); return n;
    }
    private static void headerBound(ChannelReader f) throws IOException {
        if(f.filePointer()>HEADER_LIMIT) throw new IOException("GGUF metadata exceeds safety limit");
    }
    private static long u32(ChannelReader f) throws IOException { return f.readU32LE(); }
    private static long u64(ChannelReader f) throws IOException { return f.readU64LE(); }

    /**
     * Buffered positional reader over {@link FileChannel} ({@code pread} + {@code fstat}).
     * Never mutates the channel's shared file offset and never opens {@code /proc/self/fd/N} by path.
     */
    private static final class ChannelReader {
        private final FileChannel channel;
        private final long fileLength;
        private final byte[] buf = new byte[64 * 1024];
        private long bufStart = 0L;
        private int bufLen = 0;
        private long pos = 0L;

        ChannelReader(FileChannel channel) throws IOException {
            this.channel = channel;
            this.fileLength = channel.size();
        }

        long filePointer() { return pos; }
        long length() { return fileLength; }

        void seek(long target) throws IOException {
            if (target < 0) throw new IOException("Negative GGUF seek");
            pos = target;
        }

        private void ensureBuffered() throws IOException {
            if (pos >= bufStart && pos < bufStart + bufLen) return;
            if (pos >= fileLength) throw new EOFException();
            bufStart = pos;
            bufLen = 0;
            ByteBuffer bb = ByteBuffer.wrap(buf);
            while (bufLen < buf.length && bufStart + bufLen < fileLength) {
                bb.limit(buf.length);
                bb.position(bufLen);
                int read = channel.read(bb, bufStart + bufLen);
                if (read <= 0) break;
                bufLen += read;
            }
            if (bufLen <= 0) throw new EOFException();
        }

        int readUnsignedByte() throws IOException {
            ensureBuffered();
            int b = buf[(int) (pos - bufStart)] & 0xFF;
            pos++;
            return b;
        }

        byte readByte() throws IOException {
            return (byte) readUnsignedByte();
        }

        void readFully(byte[] dst) throws IOException {
            int off = 0;
            while (off < dst.length) {
                ensureBuffered();
                int inBuf = (int) (pos - bufStart);
                int copy = Math.min(dst.length - off, bufLen - inBuf);
                System.arraycopy(buf, inBuf, dst, off, copy);
                pos += copy;
                off += copy;
            }
        }

        int readIntBE() throws IOException {
            if (pos >= bufStart && pos <= fileLength - 4 && pos + 4 <= bufStart + bufLen) {
                int i = (int) (pos - bufStart);
                pos += 4;
                return ((buf[i] & 0xFF) << 24)
                        | ((buf[i + 1] & 0xFF) << 16)
                        | ((buf[i + 2] & 0xFF) << 8)
                        | (buf[i + 3] & 0xFF);
            }
            int b0 = readUnsignedByte();
            int b1 = readUnsignedByte();
            int b2 = readUnsignedByte();
            int b3 = readUnsignedByte();
            return (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
        }

        short readShortLE() throws IOException {
            if (pos >= bufStart && pos <= fileLength - 2 && pos + 2 <= bufStart + bufLen) {
                int i = (int) (pos - bufStart);
                pos += 2;
                return (short) (((buf[i + 1] & 0xFF) << 8) | (buf[i] & 0xFF));
            }
            int b0 = readUnsignedByte();
            int b1 = readUnsignedByte();
            return (short) ((b1 << 8) | b0);
        }

        int readUnsignedShortLE() throws IOException {
            return Short.toUnsignedInt(readShortLE());
        }

        long readU32LE() throws IOException {
            if (pos >= bufStart && pos <= fileLength - 4 && pos + 4 <= bufStart + bufLen) {
                int i = (int) (pos - bufStart);
                pos += 4;
                return (buf[i] & 0xFFL)
                        | ((buf[i + 1] & 0xFFL) << 8)
                        | ((buf[i + 2] & 0xFFL) << 16)
                        | ((buf[i + 3] & 0xFFL) << 24);
            }
            long b0 = readUnsignedByte();
            long b1 = readUnsignedByte();
            long b2 = readUnsignedByte();
            long b3 = readUnsignedByte();
            return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
        }

        long readU64LE() throws IOException {
            if (pos >= bufStart && pos <= fileLength - 8 && pos + 8 <= bufStart + bufLen) {
                int i = (int) (pos - bufStart);
                pos += 8;
                return (buf[i] & 0xFFL)
                        | ((buf[i + 1] & 0xFFL) << 8)
                        | ((buf[i + 2] & 0xFFL) << 16)
                        | ((buf[i + 3] & 0xFFL) << 24)
                        | ((buf[i + 4] & 0xFFL) << 32)
                        | ((buf[i + 5] & 0xFFL) << 40)
                        | ((buf[i + 6] & 0xFFL) << 48)
                        | ((buf[i + 7] & 0xFFL) << 56);
            }
            long lo = readU32LE();
            long hi = readU32LE();
            return lo | (hi << 32);
        }
    }
}
