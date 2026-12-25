# JNI transfer-overhead experiment

The experimental AABB JNI method now receives query bounds as primitive arguments rather than a second Java array. The candidate array and output array remain batched. Java remains the default implementation pending repeatable dedicated-hardware evidence.
