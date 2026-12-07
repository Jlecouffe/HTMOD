/*
 * Port Java de reed_solomon.dart (HTCommander, Ylian Saint-Hilaire, Apache-2.0).
 * Decodeur Reed-Solomon sur GF(2^8) : syndromes / Berlekamp-Massey / Chien / Forney.
 */
package com.htmod;

final class ReedSolomon {
    static final int N = 255;
    final int nroots;
    final int fcr;
    final int primPow;
    private final int[] exp = new int[512];
    private final int[] log = new int[256];
    private final int ip;

    ReedSolomon(int nroots, int fcr, int prim, int alpha, int primPow) {
        this.nroots = nroots;
        this.fcr = fcr;
        this.primPow = primPow;
        int x = 1;
        for (int i = 0; i < 255; i++) {
            exp[i] = x;
            log[x] = i;
            x = mulNoTable(x, alpha, prim);
        }
        for (int i = 255; i < 512; i++) exp[i] = exp[i - 255];
        int inv = 1;
        for (int i = 1; i < 255; i++) {
            if ((primPow * i) % 255 == 1) { inv = i; break; }
        }
        ip = inv;
    }

    ReedSolomon(int nroots, int fcr) { this(nroots, fcr, 0x11D, 2, 1); }

    private static int mulNoTable(int a, int b, int prim) {
        int r = 0;
        while (b > 0) {
            if ((b & 1) != 0) r ^= a;
            b >>= 1;
            a <<= 1;
            if ((a & 0x100) != 0) a ^= prim;
        }
        return r & 0xFF;
    }

    private int gmul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return exp[log[a] + log[b]];
    }

    private int ginv(int a) { return exp[255 - log[a]]; }

    private int polyEval(int[] poly, int len, int x) {
        int y = poly[len - 1];
        for (int i = len - 2; i >= 0; i--) y = gmul(y, x) ^ poly[i];
        return y;
    }

    private static int[] polyAdd(int[] a, int[] b) {
        int[] r = new int[Math.max(a.length, b.length)];
        for (int i = 0; i < a.length; i++) r[i] ^= a[i];
        for (int i = 0; i < b.length; i++) r[i] ^= b[i];
        return r;
    }

    /** Decode cw (longueur 255) en place. Retourne le nombre d'erreurs corrigees, ou -1. */
    int decode(int[] cw) {
        int[] s = new int[nroots];
        boolean anyError = false;
        for (int i = 0; i < nroots; i++) {
            s[i] = polyEval(cw, cw.length, exp[(primPow * (fcr + i)) % 255]);
            if (s[i] != 0) anyError = true;
        }
        if (!anyError) return 0;

        int[] lambda = {1};
        int[] b = {1};
        int l = 0, m = 1, bb = 1;
        for (int nn = 0; nn < nroots; nn++) {
            int delta = s[nn];
            for (int i = 1; i <= l; i++) {
                if (i < lambda.length) delta ^= gmul(lambda[i], s[nn - i]);
            }
            if (delta == 0) {
                m++;
            } else {
                int scale = gmul(delta, ginv(bb));
                int[] shifted = new int[m + b.length];
                for (int i = 0; i < b.length; i++) shifted[i + m] = gmul(scale, b[i]);
                if (2 * l <= nn) {
                    int[] t = lambda.clone();
                    lambda = polyAdd(lambda, shifted);
                    l = nn + 1 - l;
                    b = t;
                    bb = delta;
                    m = 1;
                } else {
                    lambda = polyAdd(lambda, shifted);
                    m++;
                }
            }
        }

        int degLambda = lambda.length - 1;
        while (degLambda > 0 && lambda[degLambda] == 0) degLambda--;
        if (degLambda > nroots / 2) return -1;

        int[] rootsXe = new int[256];
        int[] errPos = new int[256];
        int nRoots = 0;
        for (int xe = 1; xe < 256; xe++) {
            if (polyEval(lambda, lambda.length, xe) == 0) {
                rootsXe[nRoots] = xe;
                errPos[nRoots] = (log[ginv(xe)] * ip) % 255;
                nRoots++;
            }
        }
        if (nRoots != degLambda) return -1;

        // Omega = (S * lambda) mod x^nroots
        int[] omega = new int[nroots];
        for (int i = 0; i < s.length && i < nroots; i++) {
            if (s[i] == 0) continue;
            for (int j = 0; j < lambda.length && i + j < nroots; j++) {
                omega[i + j] ^= gmul(s[i], lambda[j]);
            }
        }
        int[] lambdaPrime;
        if (lambda.length > 1) {
            lambdaPrime = new int[lambda.length - 1];
            for (int i = 1; i < lambda.length; i++) lambdaPrime[i - 1] = (i & 1) == 1 ? lambda[i] : 0;
        } else {
            lambdaPrime = new int[] {0};
        }

        for (int k = 0; k < nRoots; k++) {
            int xe = rootsXe[k];
            int pos = errPos[k];
            int num = polyEval(omega, omega.length, xe);
            int den = polyEval(lambdaPrime, lambdaPrime.length, xe);
            if (den == 0) return -1;
            int y = gmul(num, ginv(den));
            if (fcr == 0) {
                y = gmul(y, ginv(xe));
            } else if (fcr > 1) {
                y = gmul(y, exp[((fcr - 1) * log[xe]) % 255]);
            }
            cw[pos] ^= y;
        }

        for (int i = 0; i < nroots; i++) {
            if (polyEval(cw, cw.length, exp[(primPow * (fcr + i)) % 255]) != 0) return -1;
        }
        return nRoots;
    }
}
