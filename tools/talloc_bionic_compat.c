/*
 * Bionic fallback for talloc's rep_memset_explicit dependency.
 *
 * Adapted from Samba's lib/replace/replace.c implementation.
 * Copyright (C) Andrew Tridgell and the Samba Team.
 *
 * SPDX-License-Identifier: LGPL-3.0-or-later
 */
#include <string.h>

void *rep_memset_explicit(void *block, int value, size_t size)
{
    void *result = memset(block, value, size);

    /* Prevent the compiler from treating the secure clear as a dead store. */
    __asm__ volatile("" : : "r"(block) : "memory");

    return result;
}
