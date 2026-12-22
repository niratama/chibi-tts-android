#include <stdint.h>
#include <string.h>

#include "lexibit_w2c.h"
#include "wasm-rt-impl.h"

static w2c_lexibit g_inst;
static int g_initialized = 0;

int lexibit_native_init(const uint8_t* lex, uint32_t lex_len,
                        const uint8_t* model, uint32_t model_len) {
    if (g_initialized) {
        return 0;
    }
    if (!lex || !model || lex_len == 0 || model_len == 0) {
        return -1;
    }
    uint64_t total = (uint64_t)lex_len + (uint64_t)model_len;
    if (total > 0xFFFFFFFFULL) {
        return -2;
    }

    wasm_rt_init();
    wasm2c_lexibit_instantiate(&g_inst);

    u32 ptr = w2c_lexibit_reserve(&g_inst, (u32)total);
    wasm_rt_memory_t* mem = w2c_lexibit_memory(&g_inst);
    if (!mem || !mem->data || (uint64_t)ptr + total > mem->size) {
        wasm2c_lexibit_free(&g_inst);
        return -3;
    }
    memcpy(mem->data + ptr, lex, lex_len);
    memcpy(mem->data + ptr + lex_len, model, model_len);

    u32 st = w2c_lexibit_load(&g_inst, lex_len);
    if (st != 0) {
        wasm2c_lexibit_free(&g_inst);
        return -10 - (int)st;
    }

    g_initialized = 1;
    return 0;
}

int lexibit_native_read(const uint8_t* utf8, uint32_t len,
                        const uint8_t** out_ptr, uint32_t* out_len) {
    if (!g_initialized || !utf8 || !out_ptr || !out_len) {
        return -1;
    }
    u32 ptr = w2c_lexibit_reserve(&g_inst, len);
    wasm_rt_memory_t* mem = w2c_lexibit_memory(&g_inst);
    if (!mem || !mem->data || (uint64_t)ptr + (uint64_t)len > mem->size) {
        return -2;
    }
    if (len > 0) {
        memcpy(mem->data + ptr, utf8, len);
    }

    u32 rc = w2c_lexibit_read(&g_inst);
    if (rc != 0) {
        return -10 - (int)rc;
    }

    mem = w2c_lexibit_memory(&g_inst);
    u32 rptr = w2c_lexibit_result_ptr(&g_inst);
    u32 rlen = w2c_lexibit_result_len(&g_inst);
    if (!mem || !mem->data || (uint64_t)rptr + (uint64_t)rlen > mem->size) {
        return -3;
    }

    *out_ptr = mem->data + rptr;
    *out_len = rlen;
    return 0;
}
