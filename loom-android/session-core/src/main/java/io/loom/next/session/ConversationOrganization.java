/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;

import java.util.*;
import java.util.function.Predicate;

/** Pure local conversation organization. No message bodies, authentication,
 * guessed conversation kinds, network behavior, or authoritative read changes. */
public final class ConversationOrganization {
    private ConversationOrganization() {}
    public static final int MAX_FOLDERS=10, MAX_PREFERENCES=2048;
    public enum Kind { DIRECT, GROUP, SELF }
    public enum Pin { INHERIT, OFF, ON }
    public enum Mute { INHERIT, OFF, PERMANENT, UNTIL }
    public enum ArchiveView { ACTIVE, ARCHIVED, ALL }
    public static final class Key {
        public final Kind kind;
        public final String id;
        public Key(Kind kind,String id){
            this.kind=Objects.requireNonNull(kind);
            if(id==null||!id.matches("[A-Za-z0-9._:-]{1,200}"))throw new IllegalArgumentException("Invalid opaque conversation id");
            this.id=id;
        }
        @Override public boolean equals(Object o){return o instanceof Key&&((Key)o).kind==kind&&((Key)o).id.equals(id);}
        @Override public int hashCode(){return Objects.hash(kind,id);}
    }
    /** Current conversation facts supplied by the actual messaging/catalogue
     * source; count -1 means unknown, timestamp/order 0 means unknown. */
    public static final class Conversation {
        public final Key key;
        public final int authoritativeUnreadCount;
        public final boolean basePinned,baseMuted;
        public final long activityMillis,updatedOrder;
        public Conversation(Key key,int unread,boolean basePinned,boolean baseMuted,long activityMillis,long updatedOrder){
            this.key=Objects.requireNonNull(key);
            if(unread< -1||activityMillis<0||updatedOrder<0)throw new IllegalArgumentException("Invalid conversation metadata");
            this.authoritativeUnreadCount=unread;this.basePinned=basePinned;this.baseMuted=baseMuted;
            this.activityMillis=activityMillis;this.updatedOrder=updatedOrder;
        }
    }
    /** Known local clock must be an explicit caller choice. Unknown or backward
     * wall-clock state keeps time-limited mute active (privacy conservative). */
    public static final class Clock {
        public final boolean known;
        public final long epochMillis;
        private Clock(boolean known,long millis){this.known=known;epochMillis=millis;}
        public static Clock unknown(){return new Clock(false,0);}
        public static Clock known(long millis){if(millis<=0)throw new IllegalArgumentException("Invalid clock");return new Clock(true,millis);}
    }
    public static final class Preference {
        public final Pin pin;
        public final Mute mute;
        public final boolean archived,markedUnread;
        public final long muteSetAt,muteUntil;
        public static final Preference DEFAULT=new Preference(Pin.INHERIT,Mute.INHERIT,false,false,0,0);
        Preference(Pin pin,Mute mute,boolean archived,boolean markedUnread,long setAt,long until){
            this.pin=Objects.requireNonNull(pin);this.mute=Objects.requireNonNull(mute);
            if(mute==Mute.UNTIL ? setAt<=0||until<=setAt||until-setAt>365L*24*60*60*1000 : setAt!=0||until!=0)throw new IllegalArgumentException("Invalid mute interval");
            this.archived=archived;this.markedUnread=markedUnread;muteSetAt=setAt;muteUntil=until;
        }
        public Preference pin(Pin value){return new Preference(value,mute,archived,markedUnread,muteSetAt,muteUntil);}
        public Preference archive(boolean value){return new Preference(pin,mute,value,markedUnread,muteSetAt,muteUntil);}
        public Preference markedUnread(boolean value){return new Preference(pin,mute,archived,value,muteSetAt,muteUntil);}
        public Preference mute(Mute value){
            if(value==Mute.UNTIL)throw new IllegalArgumentException("Use timed mute");
            return new Preference(pin,value,archived,markedUnread,0,0);
        }
        public Preference muteFor(Clock now,long durationMillis){
            if(!Objects.requireNonNull(now).known||durationMillis<=0||durationMillis>365L*24*60*60*1000)
                throw new IllegalArgumentException("Known clock and bounded positive mute required");
            return new Preference(pin,Mute.UNTIL,archived,markedUnread,now.epochMillis,Math.addExact(now.epochMillis,durationMillis));
        }
        boolean pinned(Conversation c){return pin==Pin.INHERIT?c.basePinned:pin==Pin.ON;}
        boolean muted(Conversation c,Clock t){
            switch(mute){
                case INHERIT:return c.baseMuted;
                case OFF:return false;
                case PERMANENT:return true;
                case UNTIL:return !t.known||t.epochMillis<muteSetAt||t.epochMillis<muteUntil;
                default:throw new AssertionError();
            }
        }
        @Override public boolean equals(Object o){
            if(!(o instanceof Preference))return false;
            Preference p=(Preference)o;
            return pin==p.pin&&mute==p.mute&&archived==p.archived&&markedUnread==p.markedUnread&&muteSetAt==p.muteSetAt&&muteUntil==p.muteUntil;
        }
        @Override public int hashCode(){return Objects.hash(pin,mute,archived,markedUnread,muteSetAt,muteUntil);}
    }
    public static final class Row {
        public final Conversation conversation;
        public final boolean pinned,muted,archived,markedUnread;
        Row(Conversation c,Preference p,Clock t){conversation=c;pinned=p.pinned(c);muted=p.muted(c,t);archived=p.archived;markedUnread=p.markedUnread;}
        public boolean unread(){return conversation.authoritativeUnreadCount>0||markedUnread;}
    }
    /** Kind mask OR, status predicates AND. 0 kinds means all existing kinds. */
    public static final class Rules {
        private final int kindMask;
        public final boolean unreadOnly,pinnedOnly,mutedOnly;
        public Rules(Set<Kind> kinds,boolean unread,boolean pinned,boolean muted){
            int mask=0;for(Kind k:Objects.requireNonNull(kinds))mask|=1<<Objects.requireNonNull(k).ordinal();
            kindMask=mask;unreadOnly=unread;pinnedOnly=pinned;mutedOnly=muted;
        }
        Rules(int mask,boolean unread,boolean pinned,boolean muted){
            if((mask&~7)!=0)throw new IllegalArgumentException("Invalid kind rule");
            kindMask=mask;unreadOnly=unread;pinnedOnly=pinned;mutedOnly=muted;
        }
        int mask(){return kindMask;}
        public Set<Kind> kinds(){EnumSet<Kind> out=EnumSet.noneOf(Kind.class);for(Kind k:Kind.values())if((kindMask&(1<<k.ordinal()))!=0)out.add(k);return Collections.unmodifiableSet(out);}
        boolean matches(Row r){return (kindMask==0||(kindMask&(1<<r.conversation.key.kind.ordinal()))!=0)&&(!unreadOnly||r.unread())&&(!pinnedOnly||r.pinned)&&(!mutedOnly||r.muted);}
        @Override public boolean equals(Object o){return o instanceof Rules&&kindMask==((Rules)o).kindMask&&unreadOnly==((Rules)o).unreadOnly&&pinnedOnly==((Rules)o).pinnedOnly&&mutedOnly==((Rules)o).mutedOnly;}
        @Override public int hashCode(){return Objects.hash(kindMask,unreadOnly,pinnedOnly,mutedOnly);}
    }
    public static final class Folder {
        public final String id,name;
        public final Rules rules;
        Folder(String id,String name,Rules rules){
            if(id==null||!id.matches("[a-z0-9-]{1,80}"))throw new IllegalArgumentException("Invalid folder id");
            this.id=id;this.name=cleanName(name);this.rules=Objects.requireNonNull(rules);
        }
        public boolean locked(){return id.equals("all");}
        public boolean preset(){return PRESETS.containsKey(id);}
        public boolean matches(Row r){return locked()||rules.matches(r);}
        @Override public boolean equals(Object o){return o instanceof Folder&&id.equals(((Folder)o).id)&&name.equals(((Folder)o).name)&&rules.equals(((Folder)o).rules);}
        @Override public int hashCode(){return Objects.hash(id,name,rules);}
    }
    static String cleanName(String name){
        if(name==null)throw new IllegalArgumentException("Missing folder name");
        String v=name.trim();
        if(v.isEmpty()||v.length()>32)throw new IllegalArgumentException("Invalid folder name");
        for(int i=0;i<v.length();i++){
            char c=v.charAt(i);
            if(Character.isISOControl(c)||c==0x061c||c==0x200e||c==0x200f||(c>=0x202a&&c<=0x202e)||(c>=0x2066&&c<=0x2069))
                throw new IllegalArgumentException("Invalid folder name");
            if(Character.isHighSurrogate(c)){if(i+1>=v.length()||!Character.isLowSurrogate(v.charAt(++i)))throw new IllegalArgumentException("Invalid folder name");}
            else if(Character.isLowSurrogate(c))throw new IllegalArgumentException("Invalid folder name");
        }
        return v;
    }
    private static final Map<String,Folder> PRESETS;
    static {
        Map<String,Folder> p=new LinkedHashMap<>();
        p.put("all",new Folder("all","All Chats",new Rules(0,false,false,false)));
        p.put("unread",new Folder("unread","Unread",new Rules(0,true,false,false)));
        p.put("personal",new Folder("personal","Personal",new Rules(EnumSet.of(Kind.DIRECT,Kind.SELF),false,false,false)));
        p.put("groups",new Folder("groups","Groups",new Rules(EnumSet.of(Kind.GROUP),false,false,false)));
        p.put("pinned",new Folder("pinned","Pinned",new Rules(0,false,true,false)));
        p.put("muted",new Folder("muted","Muted",new Rules(0,false,false,true)));
        PRESETS=Collections.unmodifiableMap(p);
    }
    static Folder preset(String id){Folder p=PRESETS.get(id);if(p==null)throw new IllegalArgumentException("Unknown preset");return p;}
    public static List<Folder> defaults(){return Collections.singletonList(preset("all"));}
    public static List<Folder> recommendations(List<Folder> active){
        Set<String> current=new HashSet<>();for(Folder f:active)current.add(f.id);
        List<Folder> result=new ArrayList<>();for(Folder f:PRESETS.values())if(!current.contains(f.id))result.add(f);
        return Collections.unmodifiableList(result);
    }
    /** Only actual supplied conversations; no generated self/bot/channel. Query
     * predicate is invoked AFTER folder and archive filtering. */
    public static List<Row> select(Collection<Conversation> facts,Map<Key,Preference> local,Folder folder,ArchiveView archive,Clock now,Predicate<Conversation> search){
        Objects.requireNonNull(folder);Objects.requireNonNull(archive);Objects.requireNonNull(now);Objects.requireNonNull(search);
        List<Row> out=new ArrayList<>();Set<Key> seen=new HashSet<>();
        for(Conversation c:facts){
            if(!seen.add(c.key))throw new IllegalArgumentException("Duplicate conversation metadata");
            Row r=new Row(c,local.getOrDefault(c.key,Preference.DEFAULT),now);
            if((archive==ArchiveView.ACTIVE&&r.archived)||(archive==ArchiveView.ARCHIVED&&!r.archived)||!folder.matches(r))continue;
            if(search.test(c))out.add(r);
        }
        out.sort(Comparator.comparing((Row r)->r.pinned).reversed()
                .thenComparing(Comparator.comparingLong((Row r)->r.conversation.activityMillis).reversed())
                .thenComparing(Comparator.comparingLong((Row r)->r.conversation.updatedOrder).reversed())
                .thenComparing(r->r.conversation.key.id).thenComparing(r->r.conversation.key.kind));
        return Collections.unmodifiableList(out);
    }
}
