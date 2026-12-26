package com.coldstorage.simulator;

/** Một số đo của sensor. */
public record Reading(double temperature, double humidity, boolean doorOpen) {
}
