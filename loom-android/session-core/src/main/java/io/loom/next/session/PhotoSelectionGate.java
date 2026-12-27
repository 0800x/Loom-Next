package io.loom.next.session;
import java.util.concurrent.atomic.AtomicReference;

/** Synchronous chooser authorization. A delayed worker must match the current
 * opaque request before it opens any user-selected provider. */
final class PhotoSelectionGate {
    private final AtomicReference<String> current=new AtomicReference<>();
    void reserve(String id){if(id==null||id.isEmpty())throw new IllegalArgumentException("Photo request required");current.set(id);}
    boolean matches(String id){return id!=null&&id.equals(current.get());}
    String clear(){return current.getAndSet(null);}
    boolean cancel(String id){
        if(id==null)return false;
        for(;;){String value=current.get();if(!id.equals(value))return false;if(current.compareAndSet(value,null))return true;}
    }
}
