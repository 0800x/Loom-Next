package io.loom.next.auth;

import java.net.URI;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

/**
 * Strict generic-file descriptor parsed ONLY from an already authenticated
 * Loom-Direct-v1 plaintext. This validates framing, key format and exact
 * pinned node capability origin; it is NOT a substitute for sender signature
 * and participant identity verification.
 *
 * Never pass this transport object to a UI row (it contains a secret key
 * and capability). Instead project only name(), clearBytes(), caption()
 * and a local authenticated message identifier.
 */
public final class VerifiedFileAttachment implements AutoCloseable {
    public static final String PREFIX="\u2063loom.content.v1:";
    public static final int MAX_CONTENT_BYTES=64*1024;
    public static final int MAX_CAPTION_BYTES=32*1024;
    public enum Kind { FILE,PHOTO,VOICE,MUSIC,VIDEO }
    public static final int MAX_VOICE_BYTES=4*1024*1024, MIN_VOICE_MS=700, MAX_VOICE_MS=300000, MAX_WAVEFORM=64;
    public static final int MAX_MUSIC_BYTES=8*1024*1024, MAX_MUSIC_MS=24*60*60*1000;
    public static final int MAX_VIDEO_BYTES=8*1024*1024, MAX_VIDEO_MS=300000, MAX_VIDEO_DIMENSION=2048;
    private final String name,caption,mime;
    private final Kind kind;
    private final int width,height,durationMillis;
    private final double[] waveform;
    private final URI uri;
    private final int clearBytes;
    private byte[] key;
    private VerifiedFileAttachment(String name,String caption,URI uri,int size,byte[] key,Kind kind,String mime,int width,int height,int durationMillis,double[] waveform){
        this.durationMillis=durationMillis;this.waveform=waveform.clone();
        this.name=name;this.caption=caption;this.uri=uri;this.clearBytes=size;this.key=key;this.kind=kind;this.mime=mime;this.width=width;this.height=height;
    }
    public Kind kind(){return kind;}
    public String mime(){return mime;}
    public int width(){return width;}
    public int height(){return height;}
    public int durationMillis(){return durationMillis;}
    public double[] waveform(){return waveform.clone();}
    public String name(){return name;}
    public String caption(){return caption;}
    public int clearBytes(){return clearBytes;}
    /** Transport-only capability. Do not expose it through a UI object, intent, or log. */
    public synchronized URI downloadUri(){requireOpen();return uri;}
    synchronized byte[] copyKeyForDecryption(){requireOpen();return key.clone();}
    private void requireOpen(){if(key==null)throw new IllegalStateException("Media descriptor closed");}
    @Override public synchronized void close(){if(key!=null){Arrays.fill(key,(byte)0);key=null;}}
    @Override public String toString(){return "VerifiedFileAttachment[redacted]";}

    /** Encode the exact original Flutter v1 generic-file content frame.
     * Return value is secret E2EE plaintext; never put it in a UI or record metadata. */
    public static String encode(String caption,String fileName,String capabilityUrl,String pinnedAuthority,MediaCipher.Sealed sealed){
        if(sealed==null)throw DirectWire.fail("Missing sealed media draft");
        String text=validateCaption(caption);
        String name=sanitizeName(fileName);
        URI url=trustedUri(capabilityUrl,pinnedAuthority);
        String content=PREFIX+"{\"v\":1,\"text\":"+DirectWire.q(text)+
            ",\"attachment\":{\"kind\":\"file\",\"url\":"+DirectWire.q(url.toString())+
            ",\"key\":"+DirectWire.q(sealed.encodedKeyForEnvelope())+",\"bytes\":"+sealed.clearBytes()+
            ",\"name\":"+DirectWire.q(name)+"}}";
        requireContentSize(content);return content;
    }

    /** Exact original Flutter static image content-v1 descriptor. The caller
     * has normalized and independently decoded the outgoing bitmap; dimensions
     * and MIME are checked again against authenticated bytes on reception. */
    public static String encodePhoto(String caption,String capabilityUrl,String pinnedAuthority,MediaCipher.Sealed sealed,
            String mime,int width,int height){
        if(sealed==null)throw DirectWire.fail("Missing sealed photo draft");
        requirePhotoInfo(mime,width,height,false);
        String text=validateCaption(caption);URI url=trustedUri(capabilityUrl,pinnedAuthority);
        String content=PREFIX+"{\"v\":1,\"text\":"+DirectWire.q(text)+
            ",\"attachment\":{\"kind\":\"image\",\"url\":"+DirectWire.q(url.toString())+
            ",\"key\":"+DirectWire.q(sealed.encodedKeyForEnvelope())+",\"bytes\":"+sealed.clearBytes()+
            ",\"mime\":"+DirectWire.q(mime)+",\"width\":"+width+",\"height\":"+height+"}}";
        requireContentSize(content);return content;
    }
    /** Regular original Flutter video descriptor. Never set loopVideo or video_note. */
    public static String encodeVideo(String caption,String fileName,String capabilityUrl,String pinnedAuthority,
            MediaCipher.Sealed sealed,int width,int height,int durationMillis){
        if(sealed==null)throw DirectWire.fail("Missing sealed video draft");
        requireVideoInfo(sealed.clearBytes(),width,height,durationMillis);
        String text=validateCaption(caption),name=sanitizeName(fileName);URI url=trustedUri(capabilityUrl,pinnedAuthority);
        String content=PREFIX+"{\"v\":1,\"text\":"+DirectWire.q(text)+
            ",\"attachment\":{\"kind\":\"video\",\"url\":"+DirectWire.q(url.toString())+
            ",\"key\":"+DirectWire.q(sealed.encodedKeyForEnvelope())+",\"bytes\":"+sealed.clearBytes()+
            ",\"name\":"+DirectWire.q(name)+",\"width\":"+width+",\"height\":"+height+",\"durationMs\":"+durationMillis+"}}";
        requireContentSize(content);return content;
    }
    public static void requireVideoInfo(int bytes,int width,int height,int durationMillis){
        if(bytes<1||bytes>MAX_VIDEO_BYTES||width<1||height<1||width>MAX_VIDEO_DIMENSION||height>MAX_VIDEO_DIMENSION||
            (long)width*height>4L*1024*1024||durationMillis<1||durationMillis>MAX_VIDEO_MS)
            throw DirectWire.fail("Unsupported bounded regular video metadata");
    }
    /** Exact original Flutter audio content frame for measured voice capture. */
    public static String encodeVoice(String caption,String fileName,String capabilityUrl,String pinnedAuthority,MediaCipher.Sealed sealed,int durationMillis,double[] waveform){
        return encodeAudio(caption,fileName,capabilityUrl,pinnedAuthority,sealed,durationMillis,waveform,false);
    }
    public static String encodeMusic(String caption,String fileName,String capabilityUrl,String pinnedAuthority,MediaCipher.Sealed sealed,int durationMillis,double[] waveform){
        return encodeAudio(caption,fileName,capabilityUrl,pinnedAuthority,sealed,durationMillis,waveform,true);
    }
    private static String encodeAudio(String caption,String fileName,String capabilityUrl,String pinnedAuthority,MediaCipher.Sealed sealed,int durationMillis,double[] waveform,boolean music){
        if(sealed==null)throw DirectWire.fail("Missing sealed audio draft");
        if(music)requireMusicInfo(sealed.clearBytes(),durationMillis,waveform);else requireVoiceInfo(sealed.clearBytes(),durationMillis,waveform);
        String text=validateCaption(caption),name=sanitizeName(fileName);URI url=trustedUri(capabilityUrl,pinnedAuthority);
        StringBuilder peaks=new StringBuilder("[");
        for(double sample:waveform){if(peaks.length()>1)peaks.append(',');peaks.append(Double.toString(sample));}
        peaks.append(']');
        String content=PREFIX+"{\"v\":1,\"text\":"+DirectWire.q(text)+
            ",\"attachment\":{\"kind\":\"audio\",\"url\":"+DirectWire.q(url.toString())+
            ",\"key\":"+DirectWire.q(sealed.encodedKeyForEnvelope())+",\"bytes\":"+sealed.clearBytes()+
            ",\"name\":"+DirectWire.q(name)+",\"music\":"+music+",\"durationMs\":"+durationMillis+
            (waveform.length==0?"":",\"waveform\":"+peaks)+"}}";
        requireContentSize(content);return content;
    }
    public static void requireVoiceInfo(int size,int durationMillis,double[] waveform){
        if(size<1||size>MAX_VOICE_BYTES||durationMillis<MIN_VOICE_MS||durationMillis>MAX_VOICE_MS||waveform==null||waveform.length>MAX_WAVEFORM)
            throw DirectWire.fail("Unsupported bounded voice metadata");
        for(double value:waveform)if(!Double.isFinite(value)||value<0||value>1)throw DirectWire.fail("Invalid voice waveform");
    }
    public static void requireMusicInfo(int size,int durationMillis,double[] waveform){
        if(size<1||size>MAX_MUSIC_BYTES||durationMillis<1||durationMillis>MAX_MUSIC_MS||waveform==null||waveform.length>MAX_WAVEFORM)throw DirectWire.fail("Unsupported bounded music metadata");
        for(double value:waveform)if(!Double.isFinite(value)||value<0||value>1)throw DirectWire.fail("Invalid audio waveform");
    }
    private static void requirePhotoInfo(String mime,int w,int h,boolean allowUnknown){
        if(mime!=null&&!mime.equals("image/jpeg")&&!mime.equals("image/png")&&!mime.equals("image/webp"))
            throw DirectWire.fail("Unsupported static photo MIME");
        if(!allowUnknown&&mime==null)throw DirectWire.fail("Missing static photo MIME");
        if(allowUnknown&&w==0&&h==0)return;
        if(w<1||h<1||w>8192||h>8192||(long)w*h>16000000L)
            throw DirectWire.fail("Unsupported bounded photo dimensions");
    }
    /** Allows the optional original reply/forwarded v1 fields, but never a
     * media/control/location combination or an unsupported attachment kind. */
    public static VerifiedFileAttachment parse(String authenticatedContent,String pinnedAuthority){
        return parseKind(authenticatedContent,pinnedAuthority,false);
    }
    public static VerifiedFileAttachment parseMedia(String authenticatedContent,String pinnedAuthority){
        return parseKind(authenticatedContent,pinnedAuthority,true);
    }
    private static VerifiedFileAttachment parseKind(String authenticatedContent,String pinnedAuthority,boolean allowPhoto){
        requireContentSize(authenticatedContent);
        if(!authenticatedContent.startsWith(PREFIX))throw DirectWire.fail("Not a generic media content frame");
        try{
            StrictJson parser=new StrictJson(authenticatedContent.substring(PREFIX.length()));
            Map<String,Object> doc=parser.document();
            if(!Integer.valueOf(1).equals(doc.get("v"))||!(doc.get("text") instanceof String)||
                !(doc.get("attachment") instanceof Map)) throw DirectWire.fail("Invalid file content frame");
            only(doc,"v","text","attachment","reply","forwarded");
            if(doc.containsKey("forwarded")&&!(doc.get("forwarded") instanceof Boolean))throw DirectWire.fail("Invalid forwarded flag");
            if(doc.containsKey("reply")){
                Map<String,Object> reply=object(doc.get("reply"));
                only(reply,"clientId","text","sender");
                requireText(reply,"clientId",256,false);requireText(reply,"text",1024,true);requireText(reply,"sender",512,false);
            }
            Map<String,Object> media=object(doc.get("attachment"));
            if(!(media.get("bytes") instanceof Integer))throw DirectWire.fail("Invalid media length");
            int size=(Integer)media.get("bytes");MediaCipher.requireClearLength(size);
            String name,mime=null;int width=0,height=0,durationMillis=0;double[] waveform=new double[0];Kind kind;
            if("file".equals(media.get("kind"))){
                only(media,"kind","url","key","bytes","name");
                if(media.size()!=5)throw DirectWire.fail("Invalid file descriptor");
                name=sanitizeName(requireText(media,"name",200,false));kind=Kind.FILE;
            }else if(allowPhoto&&"image".equals(media.get("kind"))){
                only(media,"kind","url","key","bytes","name","mime","width","height","animated","sticker","cover32");
                if(media.containsKey("animated")&&!Boolean.FALSE.equals(media.get("animated"))||
                   media.containsKey("sticker")&&!Boolean.FALSE.equals(media.get("sticker")))
                    throw DirectWire.fail("Animated or sticker image is not supported");
                if(media.containsKey("mime"))mime=requireText(media,"mime",32,false);
                if(media.containsKey("width")||media.containsKey("height")){
                    if(!(media.get("width") instanceof Integer)||!(media.get("height") instanceof Integer))
                        throw DirectWire.fail("Invalid photo dimensions");
                    width=(Integer)media.get("width");height=(Integer)media.get("height");
                    if(width<1||height<1)throw DirectWire.fail("Invalid photo dimensions");
                }
                requirePhotoInfo(mime,width,height,true);
                // Original Flutter cover32 is optional. It is not secret-free
                // independently verified media, so never decode or show it here.
                if(media.containsKey("cover32")){
                    String cover=requireText(media,"cover32",8192,false);
                    if(!cover.matches("[A-Za-z0-9+/_=-]+"))throw DirectWire.fail("Invalid bounded cover metadata");
                }
                name=media.containsKey("name")?sanitizeName(requireText(media,"name",200,false)):
                    ("image/png".equals(mime)?"photo.png":"image/webp".equals(mime)?"photo.webp":"image/jpeg".equals(mime)?"photo.jpg":"photo");
                kind=Kind.PHOTO;
            }else if(allowPhoto&&"video".equals(media.get("kind"))){
                only(media,"kind","url","key","bytes","name","width","height","durationMs","cover32","loopVideo");
                if(media.containsKey("loopVideo")&&!Boolean.FALSE.equals(media.get("loopVideo")))throw DirectWire.fail("Loop video is not supported");
                if(!(media.get("width") instanceof Integer)||!(media.get("height") instanceof Integer)||!(media.get("durationMs") instanceof Integer))
                    throw DirectWire.fail("Missing bounded video metadata");
                width=(Integer)media.get("width");height=(Integer)media.get("height");durationMillis=(Integer)media.get("durationMs");
                requireVideoInfo(size,width,height,durationMillis);
                if(media.containsKey("cover32")){String cover=requireText(media,"cover32",8192,false);if(!cover.matches("[A-Za-z0-9+/_=-]+"))throw DirectWire.fail("Invalid bounded video cover metadata");}
                name=media.containsKey("name")?sanitizeName(requireText(media,"name",200,false)):"video.mp4";
                kind=Kind.VIDEO;
            }else if(allowPhoto&&"audio".equals(media.get("kind"))){
                only(media,"kind","url","key","bytes","name","music","durationMs","waveform","cover32");
                if(!(media.get("music") instanceof Boolean)||!(media.get("durationMs") instanceof Integer))throw DirectWire.fail("Invalid bounded audio descriptor");
                boolean music=Boolean.TRUE.equals(media.get("music"));
                if(media.containsKey("cover32")){if(!music)throw DirectWire.fail("Unexpected voice artwork");String cover=requireText(media,"cover32",8192,false);if(!cover.matches("[A-Za-z0-9+/_=-]+"))throw DirectWire.fail("Invalid bounded music artwork metadata");}
                name=sanitizeName(requireText(media,"name",200,false));durationMillis=(Integer)media.get("durationMs");
                if(media.containsKey("waveform")){
                    Object raw=media.get("waveform");if(!(raw instanceof List)||((List<?>)raw).size()>MAX_WAVEFORM)throw DirectWire.fail("Invalid voice waveform");
                    List<?> values=(List<?>)raw;waveform=new double[values.size()];
                    for(int i=0;i<values.size();i++){
                        Object value=values.get(i);if(!(value instanceof Integer)&&!(value instanceof BigDecimal))throw DirectWire.fail("Invalid voice sample");
                        BigDecimal exact=value instanceof Integer?BigDecimal.valueOf((Integer)value):(BigDecimal)value;
                        if(exact.compareTo(BigDecimal.ZERO)<0||exact.compareTo(BigDecimal.ONE)>0)throw DirectWire.fail("Invalid voice sample");
                        waveform[i]=exact.doubleValue();
                    }
                }
                if(music){requireMusicInfo(size,durationMillis,waveform);kind=Kind.MUSIC;}else{requireVoiceInfo(size,durationMillis,waveform);kind=Kind.VOICE;}
            }else throw DirectWire.fail("Unsupported attachment kind");
            String caption=validateCaption((String)doc.get("text"));
            URI uri=trustedUri(requireText(media,"url",1024,false),pinnedAuthority);
            byte[] key=MediaCipher.decodeKey(requireText(media,"key",44,false));
            return new VerifiedFileAttachment(name,caption,uri,size,key,kind,mime,width,height,durationMillis,waveform);
        }catch(RuntimeException e){throw DirectWire.fail("Invalid authenticated file descriptor");}
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> object(Object v){
        if(!(v instanceof Map))throw DirectWire.fail("Invalid content object");
        return (Map<String,Object>)v;
    }
    private static void only(Map<String,Object> v,String... allowed){
        for(String k:v.keySet()){boolean found=false;for(String a:allowed)if(a.equals(k)){found=true;break;}
            if(!found)throw DirectWire.fail("Unknown file content field");}
    }
    private static String requireText(Map<String,Object> v,String key,int max,boolean emptyOk){
        Object raw=v.get(key);
        if(!(raw instanceof String))throw DirectWire.fail("Invalid file content field");
        String text=(String)raw;
        if(text.length()>max||(!emptyOk&&text.isEmpty()))throw DirectWire.fail("Invalid file content field");
        DirectWire.q(text);return text;
    }
    private static String validateCaption(String value){
        if(value==null||value.length()>MAX_CAPTION_BYTES||DirectWire.utf8(value).length>MAX_CAPTION_BYTES)
            throw DirectWire.fail("Invalid file caption size");
        DirectWire.q(value);return value;
    }
    private static void requireContentSize(String text){
        if(text==null||text.isEmpty()||text.length()>MAX_CONTENT_BYTES||DirectWire.utf8(text).length>MAX_CONTENT_BYTES)
            throw DirectWire.fail("Invalid file descriptor size");
    }

    /** Exact authority including explicit port, no normalization that could move
     * requests to another origin. Caller gets the HTTPS URI to use without redirects. */
    public static URI trustedUri(String url,String pinnedAuthority){
        if(url==null||url.length()>1024||pinnedAuthority==null||pinnedAuthority.isEmpty()||pinnedAuthority.length()>320)
            throw DirectWire.fail("Untrusted attachment endpoint");
        try{
            URI uri=new URI(url),pin=new URI("https://"+pinnedAuthority);
            if(!"https".equals(uri.getScheme())||uri.getHost()==null||pin.getHost()==null||
               !pinnedAuthority.equals(pin.getRawAuthority())||!pinnedAuthority.equals(uri.getRawAuthority())||
               pin.getRawUserInfo()!=null||pin.getRawQuery()!=null||pin.getRawFragment()!=null||
               !pin.getRawPath().isEmpty()||uri.getRawUserInfo()!=null||uri.getRawQuery()!=null||uri.getRawFragment()!=null||
               !uri.getRawPath().matches("/api/v1/attachments/att_[a-f0-9]{64}")||
               !uri.getRawPath().equals(uri.getPath())||uri.getPort()==0||uri.getPort()>65535||
               !url.equals("https://"+pinnedAuthority+uri.getRawPath()))
                throw DirectWire.fail("Untrusted attachment endpoint");
            return uri;
        }catch(Exception e){throw DirectWire.fail("Untrusted attachment endpoint");}
    }

    /** Safe display/export basename, not an absolute path or a filesystem authorization. */
    public static String sanitizeName(String input){
        if(input==null||input.length()>4096)throw DirectWire.fail("Invalid file name");
        DirectWire.q(input);
        String normalized=Normalizer.normalize(input,Normalizer.Form.NFC);
        StringBuilder result=new StringBuilder();
        for(int i=0;i<normalized.length();){
            int cp=normalized.codePointAt(i);i+=Character.charCount(cp);
            int type=Character.getType(cp);
            boolean unsafe=Character.isISOControl(cp)||(type==Character.FORMAT&&cp!=0x200C&&cp!=0x200D)||
                type==Character.LINE_SEPARATOR||type==Character.PARAGRAPH_SEPARATOR||
                cp=='/'||cp=='\\'||cp==':'||cp=='<'||cp=='>'||cp=='"'||cp=='|'||cp=='?'||cp=='*'||
                cp==0x2215||cp==0x2044||cp==0xFF0F||cp==0xFF3C;
            if(unsafe)cp='_';
            if(result.length()+Character.charCount(cp)>200)break;
            result.appendCodePoint(cp);
        }
        String name=DirectMessageCodec.trimDart(result.toString());
        // Strip dot aliases, hidden/trailing-dot names and path-like names.
        int first=0,last=name.length();
        while(first<last&&(name.charAt(first)=='.'||name.charAt(first)==' '))first++;
        while(last>first&&(name.charAt(last-1)=='.'||name.charAt(last-1)==' '))last--;
        name=name.substring(first,last);
        if(name.isEmpty())return "file";
        String stem=name.split("\\.",2)[0].toUpperCase(java.util.Locale.ROOT);
        if(stem.matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")){
            if(name.length()==200){int end=199;if(Character.isHighSurrogate(name.charAt(end-1)))end--;name=name.substring(0,end);}
            name="_"+name;
        }
        return name;
    }

    /** Minimal bounded strict JSON reader: only objects, strings, nonnegative
     * integers, bounded waveform decimals/arrays and booleans. Rejects duplicate keys, trailing bytes, lenient
     * Android JSON syntax, nested arrays and deeply nested authenticated hostile input. */
    private static final class StrictJson {
        private final String s;private int p;
        StrictJson(String s){this.s=s;}
        Map<String,Object> document(){Map<String,Object> m=readObject(1);space();if(p!=s.length())bad();return m;}
        private Map<String,Object> readObject(int depth){
            if(depth>3)bad();
            take('{');Map<String,Object> out=new HashMap<>();
            space();if(peek('}')){p++;return out;}
            while(true){
                if(out.size()>=12)bad();
                String key=string();if(key.length()>64||out.containsKey(key))bad();
                take(':');out.put(key,value(depth));
                space();if(peek('}')){p++;return out;}take(',');
            }
        }
        private Object value(int depth){
            space();if(p>=s.length())bad();
            char c=s.charAt(p);
            if(c=='{')return readObject(depth+1);
            if(c=='"')return string();
            if(c=='['){
                // Only numeric waveform arrays are accepted; never nested arrays or objects.
                if(depth!=2)bad();p++;List<Object> values=new ArrayList<>();space();if(peek(']')){p++;return values;}
                while(true){if(values.size()>=MAX_WAVEFORM)bad();space();values.add(number());space();if(peek(']')){p++;return values;}take(',');}
            }
            if(c=='-'||c>='0'&&c<='9')return number();
            if(s.startsWith("true",p)){p+=4;return Boolean.TRUE;}
            if(s.startsWith("false",p)){p+=5;return Boolean.FALSE;}
            bad();return null;
        }
        private boolean digit(){return p<s.length()&&s.charAt(p)>='0'&&s.charAt(p)<='9';}
        private Object number(){
            int start=p;boolean negative=peek('-');if(negative)p++;
            if(!digit())bad();int integral=p++;while(digit())p++;
            if(p-integral>1&&s.charAt(integral)=='0')bad();boolean fraction=false;
            if(peek('.')){fraction=true;p++;if(!digit())bad();while(digit())p++;}
            if(peek('e')||peek('E')){fraction=true;p++;if(peek('+')||peek('-'))p++;int exp=p;if(!digit())bad();while(digit())p++;if(p-exp>3)bad();}
            if(p-start>64)bad();String token=s.substring(start,p);
            try{if(!fraction&&!negative)return Integer.valueOf(token);return new BigDecimal(token);}catch(NumberFormatException invalid){bad();return null;}
        }
        private String string(){
            take('"');StringBuilder result=new StringBuilder();
            while(p<s.length()){
                char c=s.charAt(p++);
                if(c=='"'){String text=result.toString();DirectWire.q(text);return text;}
                if(c<32)bad();
                if(c!='\\'){result.append(c);continue;}
                if(p>=s.length())bad();
                char e=s.charAt(p++);
                switch(e){
                    case '"':case '\\':case '/':result.append(e);break;
                    case 'b':result.append('\b');break;case 'f':result.append('\f');break;
                    case 'n':result.append('\n');break;case 'r':result.append('\r');break;case 't':result.append('\t');break;
                    case 'u':
                        if(p+4>s.length())bad();int cp=0;
                        for(int i=0;i<4;i++){char h=s.charAt(p++);int n=h>='0'&&h<='9'?h-'0':h>='a'&&h<='f'?h-'a'+10:h>='A'&&h<='F'?h-'A'+10:-1;
                            if(n<0)bad();cp=(cp<<4)|n;}
                        result.append((char)cp);break;
                    default:bad();
                }
            }
            bad();return null;
        }
        private void take(char c){space();if(!peek(c))bad();p++;}
        private boolean peek(char c){return p<s.length()&&s.charAt(p)==c;}
        private void space(){while(p<s.length()){char c=s.charAt(p);if(c==' '||c=='\t'||c=='\r'||c=='\n')p++;else break;}}
        private static void bad(){throw DirectWire.fail("Malformed file content JSON");}
    }
}

