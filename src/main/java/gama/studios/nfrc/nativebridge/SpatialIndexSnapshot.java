package gama.studios.nfrc.nativebridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable packed AABB snapshot. Indices are caller-owned IDs; no game objects cross JNI. */
public final class SpatialIndexSnapshot {
    private final double[] bounds;
    public SpatialIndexSnapshot(double[] packedBounds) {
        Objects.requireNonNull(packedBounds,"packedBounds");
        if(packedBounds.length%6!=0) throw new IllegalArgumentException("packedBounds length must be divisible by six");
        bounds=packedBounds.clone(); validate(bounds);
    }
    public int size(){return bounds.length/6;}

    /** Encodes each result as (queryIndex << 32) | unsigned snapshotIndex. */
    public long[] queryJava(double[] queries) {
        validateQueries(queries); List<Long> out=new ArrayList<>();
        for(int q=0;q<queries.length/6;q++) for(int e=0;e<size();e++)
            if(intersects(queries,q*6,bounds,e*6)) out.add(((long)q<<32)|(e&0xffff_ffffL));
        long[] result=new long[out.size()];for(int i=0;i<result.length;i++)result[i]=out.get(i);return result;
    }

    /** Measures the complete native path: snapshot transfer, grid build, batched queries, result transfer. */
    public long[] queryNativeExperimental(double[] queries) {
        validateQueries(queries);
        if(!NativeBridge.isAvailable()) throw new IllegalStateException("Native bridge is unavailable");
        return nativeBuildAndQuery(bounds,queries);
    }
    private static void validateQueries(double[] q){Objects.requireNonNull(q,"packedQueries");if(q.length%6!=0)throw new IllegalArgumentException("packedQueries length must be divisible by six");validate(q);}
    private static void validate(double[] a){
        for(int i=0;i<a.length;i+=6){
            for(int j=0;j<6;j++)if(!Double.isFinite(a[i+j]))throw new IllegalArgumentException("AABB coordinates must be finite");
            if(a[i]>a[i+3]||a[i+1]>a[i+4]||a[i+2]>a[i+5])throw new IllegalArgumentException("AABB bounds are inverted");
        }
    }
    private static boolean intersects(double[] a,int x,double[] b,int y){
        return a[x+3]>b[y]&&a[x]<b[y+3]&&a[x+4]>b[y+1]&&a[x+1]<b[y+4]&&a[x+5]>b[y+2]&&a[x+2]<b[y+5];
    }
    private static native long[] nativeBuildAndQuery(double[] bounds,double[] queries);
}
