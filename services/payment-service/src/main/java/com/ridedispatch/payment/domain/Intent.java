package com.ridedispatch.payment.domain;

/** What the trip's outcome asks for. Set once (the first trip outcome wins; trip events for one trip are ordered). */
public enum Intent { NONE, CAPTURE, VOID }
