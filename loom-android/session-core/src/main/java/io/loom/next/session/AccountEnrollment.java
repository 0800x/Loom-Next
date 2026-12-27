package io.loom.next.session;

import io.loom.next.auth.AccountIdentity;
import io.loom.next.auth.DeviceBundle;
import io.loom.next.auth.RecoveryPhrase;
import io.loom.next.auth.VerifiedDevice;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import android.util.Base64;
import org.json.JSONException;
import org.json.JSONObject;

/** Single-account enrollment state machine. Mutations serialized; encrypted record written
 * before irreversible network steps. No passwords persisted. Recovery backup may be explicitly deferred; identity custody is still
 * durable and encrypted before registration. Do not use from the UI/main thread.
 */
public final class AccountEnrollment {
    private final KeystoreVault vault;
    private final AccountApi api;
    private final String origin,nodeId;
    private static final Object LOCK=new Object();
    public enum State { PREPARED, PREPARED_RESELECT, RESTORE_PREPARED, REGISTRATION_REQUESTED, PENDING_APPROVAL, APPROVED, REJECTED, DEVICE_KEYS_SAVED, ENROLLED, SIGNED_OUT, RECOVERY_REQUIRED }
    public enum RecoveryBackup { NOT_CONFIRMED, DEFERRED, CONFIRMED }
    public static final class Result {
        public final State state; public final String requestId;
        private Result(State state,String requestId){this.state=state;this.requestId=requestId;}
    }
    public AccountEnrollment(KeystoreVault vault,AccountApi api) {
        this.vault=vault;this.api=api;this.origin=api.pinnedEndpoint();this.nodeId=api.pinnedNodeId();
    }
    private JSONObject read() throws IOException,GeneralSecurityException,JSONException{
        byte[] bytes=vault.load();if(bytes==null)return null;
        try{
            JSONObject record=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
            if(record.getInt("version")!=1 || !origin.equals(record.getString("origin")) || !nodeId.equals(record.getString("nodeId")))
                throw new SecurityException("Stored account belongs to another node");
            return record;
        }finally{Arrays.fill(bytes,(byte)0);}
    }
    private void save(JSONObject record)throws IOException,GeneralSecurityException{
        byte[] bytes=record.toString().getBytes(StandardCharsets.UTF_8);
        try{vault.save(bytes);}finally{Arrays.fill(bytes,(byte)0);}
    }
    private static String encode(byte[] bytes){return Base64.encodeToString(bytes,Base64.NO_WRAP);}
    private static byte[] entropy(JSONObject record)throws JSONException{
        byte[] bytes=Base64.decode(record.getString("identityEntropy"),Base64.DEFAULT);
        if(bytes.length!=32){Arrays.fill(bytes,(byte)0);throw new SecurityException("Invalid stored identity entropy");}
        return bytes;
    }
    /** Create/save identity without revealing words; existing matching PREPARED records are idempotent. */
    public void prepareRegistrationIdentity(String username) throws IOException,GeneralSecurityException,JSONException {
        if(username==null || !username.matches("[a-z0-9_][a-z0-9_.-]{2,31}"))throw new IllegalArgumentException("Invalid username");
        synchronized(LOCK){
            JSONObject existing=read();
            if(existing!=null){
                State state=State.valueOf(existing.getString("state"));
                if(state==State.PREPARED&&username.equals(existing.getString("username")))return;
                if(state!=State.PREPARED_RESELECT)throw new IllegalStateException("Existing local account preparation cannot be overwritten");
                existing.put("username",username).put("state",State.PREPARED.name());save(existing);return;
            }
            byte[] secret=DeviceBundle.generateSecret();
            try{
                JSONObject record=new JSONObject().put("version",1).put("origin",origin).put("nodeId",nodeId).put("username",username)
                    .put("identityEntropy",encode(secret)).put("state",State.PREPARED.name()).put("recoveryBackup",RecoveryBackup.NOT_CONFIRMED.name());
                save(record);
            }finally{Arrays.fill(secret,(byte)0);}
        }
    }
    /** Compatibility entry point for callers who explicitly choose to view the phrase. */
    public List<String> prepareRegistration(String username) throws IOException,GeneralSecurityException,JSONException {
        synchronized(LOCK){prepareRegistrationIdentity(username);return recoveryWords();}
    }
    public Result register(String username,String displayName,char[] password,String deviceName,String confirmedPhrase)
            throws IOException,GeneralSecurityException,JSONException{
        return registerInternal(username,displayName,password,deviceName,confirmedPhrase,false);
    }
    /** The caller must explain the risk and obtain an explicit "back up later" choice.
     * This defers backup only; it does not skip encrypted persistence, signed node verification,
     * registration approval, or device bundle publication. */
    public Result registerDeferred(String username,String displayName,char[] password,String deviceName)
            throws IOException,GeneralSecurityException,JSONException{
        return registerInternal(username,displayName,password,deviceName,null,true);
    }
    private static RecoveryBackup backup(JSONObject record)throws JSONException{
        if(!record.has("recoveryBackup"))return RecoveryBackup.NOT_CONFIRMED; // safe legacy migration
        return RecoveryBackup.valueOf(record.getString("recoveryBackup"));
    }
    private Result registerInternal(String username,String displayName,char[] password,String deviceName,String confirmedPhrase,boolean deferred)
            throws IOException,GeneralSecurityException,JSONException{
        synchronized(LOCK){
            byte[] local=null, confirmed=null;
            try{
                JSONObject record=read();
                if(record==null || !State.PREPARED.name().equals(record.getString("state")) || !username.equals(record.getString("username")))
                    throw new IllegalStateException("Prepare a new identity before registration");
                if(displayName==null || displayName.trim().isEmpty() || displayName.trim().length()>80 || password==null || password.length<12 || password.length>256 || deviceName==null || deviceName.trim().isEmpty() || deviceName.length()>80)
                    throw new IllegalArgumentException("Invalid registration data");
                local=entropy(record);
                if(deferred){
                    if(backup(record)!=RecoveryBackup.CONFIRMED)record.put("recoveryBackup",RecoveryBackup.DEFERRED.name());
                }else{
                    confirmed=RecoveryPhrase.decode(confirmedPhrase);
                    if(!MessageDigest.isEqual(local,confirmed))throw new SecurityException("Recovery confirmation does not match");
                    record.put("recoveryBackup",RecoveryBackup.CONFIRMED.name());
                }
                // Persist the user's backup choice before any network request, including challenge.
                save(record);
                AccountApi.Registration response;
                try{response=api.register(username,displayName,new String(password),deviceName,AccountIdentity.fromEntropy(local),()->{
                    record.put("state",State.REGISTRATION_REQUESTED.name());save(record);
                });}
                catch(AccountApi.HttpError rejection){
                    if(rejection.definitePreRegistrationRejection()&&State.REGISTRATION_REQUESTED.name().equals(record.getString("state"))){
                        record.put("state",State.PREPARED_RESELECT.name());save(record);
                    }
                    throw rejection;
                }
                if(response.session==null){
                    record.put("registrationRequestId",response.requestId).put("state",State.PENDING_APPROVAL.name());save(record);
                    return new Result(State.PENDING_APPROVAL,response.requestId);
                }
                return enroll(record,response.session,local,deviceName);
            }finally{if(local!=null)Arrays.fill(local,(byte)0);if(confirmed!=null)Arrays.fill(confirmed,(byte)0);if(password!=null)Arrays.fill(password,'\0');}
        }
    }
    public Result pollPending()throws IOException,GeneralSecurityException,JSONException{
        synchronized(LOCK){
            JSONObject record=read();
            if(record==null || !State.PENDING_APPROVAL.name().equals(record.getString("state")))throw new IllegalStateException("No pending registration");
            return poll(record);
        }
    }
    private Result poll(JSONObject record)throws IOException,GeneralSecurityException,JSONException{
        String id=record.getString("registrationRequestId");
        String status=api.registrationStatus(id,record.getString("username"));
        State state="approved".equals(status)?State.APPROVED:"rejected".equals(status)?State.REJECTED:State.PENDING_APPROVAL;
        record.put("state",state.name());save(record);return new Result(state,id);
    }
    /** Fresh installs and explicit imports still require the existing recovery phrase. */
    public Result login(String username,char[] password,String deviceName,String recoveryPhrase)
            throws IOException,GeneralSecurityException,JSONException {
        return loginInternal(username,password,deviceName,recoveryPhrase,false);
    }
    private static boolean savedLoginState(State state){
        return state==State.PREPARED||state==State.REGISTRATION_REQUESTED||state==State.PENDING_APPROVAL||
            state==State.APPROVED||state==State.SIGNED_OUT||state==State.RECOVERY_REQUIRED;
    }
    /** Only matching local generated/previously restored custody can skip typing the phrase.
     * This never creates/replaces an identity, and still checks the node's identity receipt. */
    public boolean canUseSavedIdentity(String username)throws IOException,GeneralSecurityException,JSONException{
        synchronized(LOCK){
            JSONObject r=read();
            return r!=null&&username!=null&&username.trim().toLowerCase(Locale.ROOT).equals(r.getString("username"))&&
                savedLoginState(State.valueOf(r.getString("state")));
        }
    }
    public Result loginWithSavedIdentity(String username,char[] password,String deviceName)
            throws IOException,GeneralSecurityException,JSONException{
        return loginInternal(username,password,deviceName,null,true);
    }
    private Result loginInternal(String username,char[] password,String deviceName,String recoveryPhrase,boolean useSaved)
            throws IOException,GeneralSecurityException,JSONException {
        synchronized(LOCK){
            byte[] secret=null, prior=null;
            try{
                String normalized=username.trim().toLowerCase(Locale.ROOT);
                if(!normalized.matches("[a-z0-9_][a-z0-9_.-]{2,31}")||password==null||password.length<10||password.length>512)
                    throw new IllegalArgumentException("Invalid login data");
                JSONObject record=read();
                if(useSaved){
                    if(record==null||!normalized.equals(record.getString("username"))||!savedLoginState(State.valueOf(record.getString("state"))))
                        throw new SecurityException("No matching reusable local identity; restore the recovery phrase");
                    secret=entropy(record);
                }else{
                    secret=RecoveryPhrase.decode(recoveryPhrase);
                    if(record!=null){
                        State state=State.valueOf(record.getString("state"));
                        if(!savedLoginState(state)&&state!=State.RESTORE_PREPARED)
                            throw new IllegalStateException("Existing local enrolled device cannot be overwritten");
                        prior=entropy(record);
                        if(!normalized.equals(record.getString("username")) || !MessageDigest.isEqual(prior,secret)){
                            // Only an explicitly unconfirmed restoration can be corrected.
                            if(state!=State.RESTORE_PREPARED)throw new SecurityException("Recovery does not match saved account");
                            record.put("username",normalized).put("identityEntropy",encode(secret));save(record);
                        }
                    }else{
                        record=new JSONObject().put("version",1).put("origin",origin).put("nodeId",nodeId).put("username",normalized)
                            .put("identityEntropy",encode(secret)).put("state",State.RESTORE_PREPARED.name())
                            .put("recoveryBackup",RecoveryBackup.NOT_CONFIRMED.name());save(record);
                    }
                }
                if(State.PENDING_APPROVAL.name().equals(record.getString("state"))&&poll(record).state!=State.APPROVED)
                    throw new IllegalStateException("Operator approval not granted");
                AccountApi.Session session=api.login(normalized,new String(password));
                if(!AccountIdentity.fromEntropy(secret).identityId.equals(session.identityId))
                    throw new SecurityException("Recovered identity does not match server account");
                if(!useSaved){
                    // The phrase matched the server's real identity, not merely a tentative import.
                    record.put("recoveryBackup",RecoveryBackup.CONFIRMED.name());
                    // enroll() atomically commits the validated backup status with DEVICE_KEYS_SAVED.
                }
                return enroll(record,session,secret,deviceName);
            }finally{if(secret!=null)Arrays.fill(secret,(byte)0);if(prior!=null)Arrays.fill(prior,(byte)0);if(password!=null)Arrays.fill(password,'\0');}
        }
    }
    /** Read local state without changing the saved account. */
    public State state() throws IOException,GeneralSecurityException,JSONException {
        synchronized(LOCK){JSONObject r=read();return r==null?null:State.valueOf(r.getString("state"));}
    }
    public String username() throws IOException,GeneralSecurityException,JSONException {
        synchronized(LOCK){JSONObject r=read();return r==null?null:r.getString("username");}
    }
    /** Safe status for a settings badge; it reveals neither words nor keys. */
    public RecoveryBackup backupState()throws IOException,GeneralSecurityException,JSONException{
        synchronized(LOCK){
            JSONObject r=read();return r==null?RecoveryBackup.NOT_CONFIRMED:backup(r);
        }
    }
    private JSONObject recoveryRecord()throws IOException,GeneralSecurityException,JSONException{
        JSONObject r=read();
        if(r==null||State.RESTORE_PREPARED.name().equals(r.getString("state")))
            throw new IllegalStateException("No verified or locally generated identity to back up");
        return r;
    }
    /** Call only on explicit user action in a FLAG_SECURE, non-autofill backup screen.
     * Never copy words to analytics, clipboard, logs, Bundles, or network. */
    public List<String> recoveryWords() throws IOException,GeneralSecurityException,JSONException {
        synchronized(LOCK){
            byte[] local=entropy(recoveryRecord());
            try{return RecoveryPhrase.encode(local);}finally{Arrays.fill(local,(byte)0);}
        }
    }
    /** Confirmation is optional for enrollment, but this status can only become CONFIRMED
     * after the provided phrase exactly reconstructs the already persisted identity. */
    public void confirmRecoveryBackup(String phrase)throws IOException,GeneralSecurityException,JSONException{
        synchronized(LOCK){
            byte[] local=null,entered=null;
            try{
                JSONObject r=recoveryRecord();
                local=entropy(r);entered=RecoveryPhrase.decode(phrase);
                if(!MessageDigest.isEqual(local,entered))throw new SecurityException("Recovery confirmation does not match");
                r.put("recoveryBackup",RecoveryBackup.CONFIRMED.name());save(r);
            }finally{if(local!=null)Arrays.fill(local,(byte)0);if(entered!=null)Arrays.fill(entered,(byte)0);}
        }
    }
    /** Restore the same saved bundle, checking the cryptographic fields against its seeds. */
    private DeviceBundle reconstruct(JSONObject r,byte[] identity,byte[] signing,byte[] agreement) throws JSONException {
        JSONObject old=r.getJSONObject("deviceBundle");
        DeviceBundle bundle=DeviceBundle.create(identity,signing,agreement,r.getString("deviceId"),old.getString("deviceName"),r.getLong("bundleCreatedAtMillis"));
        if(!old.getString("fingerprint").equals(bundle.fingerprint) || !old.getString("deviceSignature").equals(bundle.deviceSignature) || !old.getString("identitySignature").equals(bundle.identitySignature))
            throw new SecurityException("Stored device bundle failed reconstruction");
        return bundle;
    }
    private static byte[] seed(JSONObject r,String field)throws JSONException{
        byte[] b=Base64.decode(r.getString(field),Base64.DEFAULT);
        if(b.length!=32){Arrays.fill(b,(byte)0);throw new SecurityException("Invalid stored device secret");}
        return b;
    }
    /** Reconcile an interrupted identical publication; never generate another device. */
    public Result resumePublication()throws IOException,GeneralSecurityException,JSONException{
        synchronized(LOCK){
            JSONObject r=read();
            if(r==null || !State.DEVICE_KEYS_SAVED.name().equals(r.getString("state")))throw new IllegalStateException("No interrupted enrollment");
            byte[] identity=null, signing=null, agreement=null;
            try{
                identity=entropy(r);signing=seed(r,"deviceSigningSeed");agreement=seed(r,"deviceAgreementSeed");
                AccountApi.Session session=api.restoreSession(r);
                DeviceBundle bundle=reconstruct(r,identity,signing,agreement);
                // If the original access token has expired, refresh succeeds only when the
                // node actually received the original bundle. An unpublished/expired session
                // requires explicit recovery rather than silently creating a new device.
                if(r.getLong("accessExpiresAt")<=System.currentTimeMillis()+30000L){
                    session=api.refresh(session,api.restoredPublication(session,bundle),signing);
                    storeSession(r,session);save(r);
                }
                api.publishInitialBundle(session,bundle,signing);
                r.put("state",State.ENROLLED.name());save(r);return new Result(State.ENROLLED,null);
            }finally{if(identity!=null)Arrays.fill(identity,(byte)0);if(signing!=null)Arrays.fill(signing,(byte)0);if(agreement!=null)Arrays.fill(agreement,(byte)0);}
        }
    }
    /** Return a valid session only for an enrolled account. Rotation is serialized and
      * the replacement receipt is atomically persisted before being returned. If a
      * rotating refresh response is lost, the server has no idempotency key; fail closed. */
    public AccountApi.Session session()throws IOException,GeneralSecurityException,JSONException{
        synchronized(LOCK){
            JSONObject r=read();if(r==null || !State.ENROLLED.name().equals(r.getString("state")))throw new IllegalStateException("Account not enrolled");
            AccountApi.Session previous=api.restoreSession(r);
            if(r.getLong("accessExpiresAt")>System.currentTimeMillis()+30000L)return previous;
            byte[] identity=null, signing=null, agreement=null;
            try{
                identity=entropy(r);signing=seed(r,"deviceSigningSeed");agreement=seed(r,"deviceAgreementSeed");
                DeviceBundle bundle=reconstruct(r,identity,signing,agreement);
                AccountApi.Session next=api.refresh(previous,api.restoredPublication(previous,bundle),signing);
                storeSession(r,next);save(r);return next;
            }finally{if(identity!=null)Arrays.fill(identity,(byte)0);if(signing!=null)Arrays.fill(signing,(byte)0);if(agreement!=null)Arrays.fill(agreement,(byte)0);}
        }
    }
    /** Existing authenticated local enrollment only, without online refresh.
     * For device-bound encrypted custody/queue staging; NEVER use the returned
     * potentially expired token for a network request. */
    AccountApi.Session localSessionForCustody()throws IOException,GeneralSecurityException,JSONException{
        synchronized(LOCK){
            JSONObject r=read();
            if(r==null||!State.ENROLLED.name().equals(r.getString("state")))throw new IllegalStateException("Account not enrolled");
            return api.restoreSession(r);
        }
    }
    /** Scoped credentials for encrypted messages. Never pass to the view or log them. */
    static final class DeviceContext implements AutoCloseable{
        final AccountApi.Session session;final String identityPublicKey,identityFingerprint;final VerifiedDevice local;
        final byte[] signingSeed,agreementSeed;
        DeviceContext(AccountApi.Session session,String identityPublicKey,String identityFingerprint,VerifiedDevice local,byte[] signing,byte[] agreement){
            this.session=session;this.identityPublicKey=identityPublicKey;this.identityFingerprint=identityFingerprint;this.local=local;this.signingSeed=signing;this.agreementSeed=agreement;
        }
        @Override public void close(){Arrays.fill(signingSeed,(byte)0);Arrays.fill(agreementSeed,(byte)0);}
    }
    DeviceContext openDeviceContext()throws IOException,GeneralSecurityException,JSONException{
        synchronized(LOCK){
            AccountApi.Session session=session();JSONObject r=read();
            byte[] identity=null, signing=null, agreement=null;
            try{
                identity=entropy(r);signing=seed(r,"deviceSigningSeed");agreement=seed(r,"deviceAgreementSeed");
                AccountIdentity key=AccountIdentity.fromEntropy(identity);
                if(!session.identityId.equals(key.identityId))throw new SecurityException("Identity does not match enrolled session");
                DeviceBundle b=reconstruct(r,identity,signing,agreement);
                VerifiedDevice verified=VerifiedDevice.verify(new JSONObject(new String(b.wireBytes(),StandardCharsets.UTF_8)),key.identityId,key.publicKey);
                DeviceContext ctx=new DeviceContext(session,key.publicKey,key.fingerprint,verified,signing,agreement);
                signing=null;agreement=null;return ctx;
            }finally{if(identity!=null)Arrays.fill(identity,(byte)0);if(signing!=null)Arrays.fill(signing,(byte)0);if(agreement!=null)Arrays.fill(agreement,(byte)0);}
        }
    }
    /** Called only after ChatApi verifies server-side revocation for the exact device.
      * Keep recovery entropy encrypted, remove all session/device credentials. */
    void finishSignOut(String deviceId)throws Exception{
        synchronized(LOCK){
            JSONObject r=read();
            if(r==null||!State.ENROLLED.name().equals(r.getString("state"))||!deviceId.equals(r.getString("deviceId")))throw new SecurityException("Revocation does not match saved device");
            clearDeviceRecord(r,State.SIGNED_OUT);
        }
    }
    /** Explicit local recovery only, after the user understands that the old device
     * may remain registered on the node. Never called automatically on a 401/timeout. */
    public void prepareDeviceRecovery()throws Exception{
        synchronized(LOCK){
            JSONObject r=read();
            if(r==null||(!State.ENROLLED.name().equals(r.getString("state"))&&!State.DEVICE_KEYS_SAVED.name().equals(r.getString("state"))))
                throw new IllegalStateException("No device requiring recovery");
            clearDeviceRecord(r,State.RECOVERY_REQUIRED);
        }
    }
    private void clearDeviceRecord(JSONObject r,State next)throws Exception{
        for(String field:new String[]{"identityId","accountId","deviceId","address","accessToken","refreshToken","accessExpiresAt","deviceSigningSeed","deviceAgreementSeed","deviceBundle","bundleCreatedAtMillis","registrationRequestId"})r.remove(field);
        r.put("state",next.name());save(r);
    }
    private static void storeSession(JSONObject r,AccountApi.Session session)throws JSONException{
        r.put("identityId",session.identityId).put("accountId",session.accountId).put("deviceId",session.deviceId).put("address",session.address)
                .put("accessToken",session.accessToken).put("refreshToken",session.refreshToken)
                .put("accessExpiresAt",System.currentTimeMillis()+1000L*session.expiresInSeconds);
    }
    private Result enroll(JSONObject record,AccountApi.Session session,byte[] identity,String deviceName)
            throws IOException,GeneralSecurityException,JSONException{
        byte[] signing=DeviceBundle.generateSecret(),agreement=DeviceBundle.generateSecret();
        try{
            long created=System.currentTimeMillis();
            DeviceBundle bundle=DeviceBundle.create(identity,signing,agreement,session.deviceId,deviceName,created);
            storeSession(record,session);
            record.put("state",State.DEVICE_KEYS_SAVED.name()).put("bundleCreatedAtMillis",created)
                    .put("deviceSigningSeed",encode(signing)).put("deviceAgreementSeed",encode(agreement))
                    .put("deviceBundle",new JSONObject(new String(bundle.wireBytes(),StandardCharsets.UTF_8)));
            // A crash/network failure keeps the same keys and receipt recoverable; no silent regen.
            save(record);
            api.publishInitialBundle(session,bundle,signing);
            record.put("state",State.ENROLLED.name());save(record);
            return new Result(State.ENROLLED,null);
        }finally{Arrays.fill(signing,(byte)0);Arrays.fill(agreement,(byte)0);}
    }
}
