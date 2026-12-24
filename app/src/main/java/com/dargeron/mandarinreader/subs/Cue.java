package com.dargeron.mandarinreader.subs;

/** One subtitle. Number and time are kept as they were written, so an SRT comes back with the same frame. */
public record Cue(String number, String time, String text) {}
