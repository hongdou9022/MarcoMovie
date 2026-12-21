package com.pilipala.marcomovie;

import java.util.Map;

/** A managed detail must not borrow an independently owned website record. */
final class ManagedResumeBindings {
    private ManagedResumeBindings() {}
    static boolean allowed(Map<String,String> ownerByRef, String target, String candidate) {
        if (target == null || candidate == null || target.isEmpty() || candidate.isEmpty()) return false;
        if (target.equals(candidate)) return true;
        String media = ownerByRef.get(target);
        return media != null && media.equals(ownerByRef.get(candidate));
    }
}
