package com.d5rg.musicplayer;

interface ITouchInjectorService {
    void pointerDown(int pointerId, float x, float y);
    void pointerUp(int pointerId);
    void releaseAll();
    int getUid();
    void destroy();
}
