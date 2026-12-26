package com.prashantroy.musehands;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
/** Explicit BouncyCastle lightweight Ed25519 verifier. No JCA provider registration. */
public final class Ed25519 {
    private Ed25519(){}
    public static boolean verify(byte[] publicKey, byte[] message, byte[] signature){
        try{
            if(publicKey==null||signature==null||publicKey.length!=32||signature.length!=64) return false;
            Ed25519Signer signer=new Ed25519Signer();
            signer.init(false,new Ed25519PublicKeyParameters(publicKey,0));
            signer.update(message,0,message.length);
            return signer.verifySignature(signature);
        }catch(Exception e){return false;}
    }
    public static byte[] signingBytes(byte[] rawBody){
        byte[] prefix="muse-hands-v1\nPOST\n/v1/command\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] out=new byte[prefix.length+rawBody.length];
        System.arraycopy(prefix,0,out,0,prefix.length);
        System.arraycopy(rawBody,0,out,prefix.length,rawBody.length);
        return out;
    }
}
