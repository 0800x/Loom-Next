/* Scoped socket hardening of original Loom Wi-Fi Direct bearer, GPL-3.0. */
package io.loom.next.dtn.radio;
import android.net.*;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pInfo;
import java.net.*;
import java.util.*;
import java.io.IOException;

/** No guessed interface/IP or process-default routing. */
final class P2pScope {
    final String ifaceName;final InetAddress local,owner;final int prefix;final Network network;
    private P2pScope(String name,InetAddress local,InetAddress owner,int prefix,Network network){ifaceName=name;this.local=local;this.owner=owner;this.prefix=prefix;this.network=network;}
    static boolean sameSubnet(InetAddress a,InetAddress b,int bits){
        if(a==null||b==null)return false;byte[] x=a.getAddress(),y=b.getAddress();if(x.length!=y.length||bits<=0||bits>x.length*8)return false;
        for(int i=0;i<bits/8;i++)if(x[i]!=y[i])return false;int remainder=bits%8;if(remainder==0)return true;int mask=(0xff<<(8-remainder))&0xff;return ((x[bits/8]^y[bits/8])&mask)==0;
    }
    static boolean usable(InetAddress address){return address!=null&&!address.isAnyLocalAddress()&&!address.isLoopbackAddress()&&!address.isMulticastAddress();}
    static boolean usablePeer(InetAddress address,InetAddress local,int prefix){
        if(!usable(address)||address.equals(local)||!sameSubnet(address,local,prefix))return false;
        byte[] raw=address.getAddress();if(raw.length==4&&prefix<31){boolean zero=true,ones=true;for(int bit=prefix;bit<32;bit++){boolean one=(raw[bit/8]&(1<<(7-bit%8)))!=0;zero&=!one;ones&=one;}if(zero||ones)return false;}
        return true;
    }
    private static InetAddress scoped(InetAddress a,NetworkInterface iface)throws UnknownHostException{return a instanceof Inet6Address&&a.isLinkLocalAddress()?Inet6Address.getByAddress(null,a.getAddress(),iface):a;}
    static P2pScope locate(WifiP2pGroup group,WifiP2pInfo info,ConnectivityManager cm,boolean ownerRole)throws IOException{
        if(group==null||info==null||!info.groupFormed||group.isGroupOwner()!=ownerRole||info.isGroupOwner!=ownerRole||!usable(info.groupOwnerAddress))return null;
        String name=group.getInterface();if(name==null||!name.matches("[A-Za-z0-9_.-]{1,32}")||name.equals("lo"))return null;
        NetworkInterface iface=NetworkInterface.getByName(name);if(iface==null||!iface.isUp()||iface.isLoopback())return null;
        InetAddress owner=scoped(info.groupOwnerAddress,iface);InetAddress local=null;int prefix=0;
        for(InterfaceAddress entry:iface.getInterfaceAddresses()){
            InetAddress address=entry.getAddress();int bits=entry.getNetworkPrefixLength();
            if(!usable(address)||!sameSubnet(address,owner,bits)||ownerRole!=address.equals(owner))continue;
            if(local!=null&&!local.equals(address))return null;local=scoped(address,iface);prefix=bits;
        }
        if(local==null||!ownerRole&&!usablePeer(owner,local,prefix))return null;
        // Socket bound to an exact interface address must not be ambiguous with another interface.
        Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();if(all==null)return null;
        while(all.hasMoreElements()){NetworkInterface other=all.nextElement();if(name.equals(other.getName()))continue;
            Enumeration<InetAddress> addresses=other.getInetAddresses();while(addresses.hasMoreElements()){InetAddress address=addresses.nextElement();if(local.equals(address)||sameSubnet(local,address,prefix))return null;}}
        Network network=null;
        if(!ownerRole){
            // Some Android implementations do not expose Wi-Fi P2P as a public
            // Network. Fail closed rather than use a process-default route.
            for(Network n:cm.getAllNetworks()){
                LinkProperties lp=cm.getLinkProperties(n);NetworkCapabilities caps=cm.getNetworkCapabilities(n);
                if(lp==null||caps==null||!name.equals(lp.getInterfaceName())||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))continue;
                boolean ownsAddress=false,connectedRoute=false;
                for(LinkAddress la:lp.getLinkAddresses())if(local.equals(la.getAddress()))ownsAddress=true;
                for(RouteInfo route:lp.getRoutes())if(!route.isDefaultRoute()&&!route.hasGateway()&&name.equals(route.getInterface())&&route.matches(owner))connectedRoute=true;
                if(!ownsAddress||!connectedRoute)continue;if(network!=null&&!network.equals(n))return null;network=n;
            }
            if(network==null)return null;
        }
        return new P2pScope(name,local,owner,prefix,network);
    }
    boolean accepts(Socket socket){return socket.isConnected()&&local.equals(socket.getLocalAddress())&&usablePeer(socket.getInetAddress(),local,prefix);}
    boolean connectedToOwner(Socket socket){return accepts(socket)&&owner.equals(socket.getInetAddress());}
}
