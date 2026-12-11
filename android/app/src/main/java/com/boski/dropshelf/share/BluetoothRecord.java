package com.boski.dropshelf.share;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** One direction of a freshly authenticated session. Never reuse session keys. */
final class BluetoothRecord {
    private final SecretKeySpec key;
    private long sequence;
    BluetoothRecord(byte[] key) throws GeneralSecurityException {
        if (key.length != 32) throw new GeneralSecurityException("Invalid key");
        this.key = new SecretKeySpec(key, "AES");
    }
    private byte[] header() { return ByteBuffer.allocate(8).putLong(sequence).array(); }
    private Cipher cipher(int mode, byte[] h) throws GeneralSecurityException {
        if (sequence == Long.MAX_VALUE) throw new GeneralSecurityException("Session exhausted");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, key, new GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).put(h).array()));
        c.updateAAD(h); return c;
    }
    synchronized byte[] seal(byte[] plain) throws GeneralSecurityException {
        if (plain.length < 1 || plain.length > 16384) throw new GeneralSecurityException("Invalid size");
        byte[] h = header(), body = cipher(Cipher.ENCRYPT_MODE,h).doFinal(plain);
        byte[] result = ByteBuffer.allocate(8+body.length).put(h).put(body).array();
        sequence++; return result;
    }
    synchronized byte[] open(byte[] record) throws GeneralSecurityException {
        if (record.length < 25 || record.length > 16408) throw new GeneralSecurityException("Invalid size");
        byte[] h = header();
        if (!Arrays.equals(h, Arrays.copyOf(record,8))) throw new GeneralSecurityException("Unexpected sequence");
        byte[] plain = cipher(Cipher.DECRYPT_MODE,h).doFinal(record,8,record.length-8);
        sequence++; return plain;
    }
}
