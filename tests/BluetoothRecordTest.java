package com.boski.dropshelf.share;
import java.util.Arrays;
import java.security.GeneralSecurityException;
public class BluetoothRecordTest {
    interface Checked { void run() throws Exception; }
    static void reject(Checked c) throws Exception { try { c.run(); } catch (GeneralSecurityException expected) { return; } throw new AssertionError("Accepted invalid record"); }
    public static void main(String[] args) throws Exception {
        byte[] key = new byte[32]; BluetoothRecord tx = new BluetoothRecord(key), rx = new BluetoothRecord(key);
        byte[] p = {1,2,3}, a = tx.seal(p), b = tx.seal(new byte[16384]);
        for(byte v:a) System.out.printf("%02x",v); System.out.println();
        reject(() -> rx.open(b)); byte[] bad = a.clone(); bad[bad.length-1] ^= 1;
        reject(() -> rx.open(bad)); reject(() -> new BluetoothRecord(new byte[31]));
        if(!Arrays.equals(p,rx.open(a))) throw new AssertionError();
        reject(() -> rx.open(a)); if(rx.open(b).length!=16384) throw new AssertionError();
        reject(() -> tx.seal(new byte[16385])); reject(() -> tx.seal(new byte[0]));
        System.out.println("PASS");
    }
}
