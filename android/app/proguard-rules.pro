# R8 types the continuation parameter of this coroutines method, and of its accessor, as Continuation in
# some builds and as ContinuationImpl in others, so two release builds of the same commit differ. Keeping
# their signatures makes the build reproducible. Seen with R8 9.5.29 and 9.5.34.
-keepclassmembers,allowshrinking,allowobfuscation class kotlinx.coroutines.flow.FlowKt__LimitKt {
    *** *emitAbort$FlowKt__LimitKt(...);
}
