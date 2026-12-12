package com.d5rg.musicplayer;

interface ITouchInjectorService {
    void pointerDown(int pointerId, float x, float y) = 1;
    void pointerUp(int pointerId) = 2;
    void releaseAll() = 3;
    int getUid() = 4;
    // Shizuku official destroy transaction code (FIRST_CALL_TRANSACTION + 16777114 = 16777115)
    void destroy() = 16777114;
}
