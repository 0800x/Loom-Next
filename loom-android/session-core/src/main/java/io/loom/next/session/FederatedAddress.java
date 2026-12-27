/* SPDX-License-Identifier: GPL-3.0-only */
package io.loom.next.session;
import java.net.URI;
import java.util.Locale;
/** Canonical original Loom address; only a typed directory lookup parameter, never a request URL. */
final class FederatedAddress {
    final String canonical,authority;
    private FederatedAddress(String canonical,String authority){this.canonical=canonical;this.authority=authority;}
    static boolean nodeId(String id){return id!=null&&id.matches("node:[A-Za-z0-9_-]{43}");}
    static FederatedAddress parse(String address){
        if(address==null||address.length()>360||!address.startsWith("@")||!address.equals(address.trim())||!address.equals(address.toLowerCase(Locale.ROOT)))throw new SecurityException("Invalid canonical Loom address");int colon=address.indexOf(':',1);
        if(colon<1||!address.substring(1,colon).matches("[a-z0-9_][a-z0-9_.-]{2,31}"))throw new SecurityException("Invalid canonical Loom address");String authority=address.substring(colon+1);validateAuthority(authority);return new FederatedAddress(address,authority);
    }
    private static void validateAuthority(String authority){
        if(authority.isEmpty()||authority.length()>320)throw new SecurityException("Invalid Loom authority");for(int i=0;i<authority.length();i++){char ch=authority.charAt(i);if(!(ch>='a'&&ch<='z'||ch>='0'&&ch<='9'||".:-[]".indexOf(ch)>=0))throw new SecurityException("Invalid Loom authority");}
        try{URI u=new URI("https://"+authority);if(u.getHost()==null||u.getRawUserInfo()!=null||u.getRawQuery()!=null||u.getRawFragment()!=null||u.getRawPath()!=null&&!u.getRawPath().isEmpty()||!authority.equals(u.getRawAuthority()))throw new SecurityException("Invalid Loom authority");String host=u.getHost();int port=u.getPort();if(port==0||port==443||port>65535)throw new SecurityException("Noncanonical Loom port");
            // URI validates bracketed IPv6 syntax without DNS; exact home response still must use
            // identical canonical spelling. No IDN conversion/network call within this parser.
            if(host.startsWith("[")){if(!host.endsWith("]")||!host.substring(1,host.length()-1).matches("[0-9a-f:.]+"))throw new SecurityException("Invalid IPv6 authority");}
            else{if(host.endsWith(".")||host.length()>253)throw new SecurityException("Noncanonical Loom host");String[] labels=host.split("\\.",-1);boolean numeric=true;for(String label:labels){if(!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))throw new SecurityException("Invalid Loom host label");numeric&=label.matches("[0-9]+");}if(!numeric&&(labels[labels.length-1].matches("[0-9]+")||labels[labels.length-1].matches("0x[0-9a-f]+")))throw new SecurityException("Ambiguous numeric Loom authority");if(numeric){if(labels.length!=4)throw new SecurityException("Noncanonical IPv4 address");for(String label:labels)if(label.length()>3||label.length()>1&&label.startsWith("0")||Integer.parseInt(label)>255)throw new SecurityException("Noncanonical IPv4 address");}}
            String normalized=host+(port<0?"":":"+port);if(!authority.equals(normalized))throw new SecurityException("Noncanonical Loom authority");
        }catch(java.net.URISyntaxException|NumberFormatException malformed){throw new SecurityException("Invalid Loom authority");}
    }
    static boolean isLocal(String address,String home){return parse(address).authority.equals(home);}
    static boolean validPeerNode(String address,String nodeId,String localAuthority,String ownNode){return nodeId(nodeId)&&(isLocal(address,localAuthority)?ownNode.equals(nodeId):!ownNode.equals(nodeId));}
}
