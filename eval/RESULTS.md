## Reproduction

| Run | Bugs | Reproduced | In-loop precision | Valid but rejected | Avg attempts (success) | Tokens/bug | Time/bug |
|---|---|---|---|---|---|---|---|
| defects4j-cli-agent-qwen2.5-coder-7b-instruct-gguf_q4_k_m | 10 | 1 | 50.0% | 0 | 1.0 | 17229 | 120s |
| defects4j-cli-single-qwen2.5-coder-7b-instruct-gguf_q4_k_m | 10 | 1 | 50.0% | 0 | 1.0 | 2972 | 46s |
| defects4j-csv-agent-qwen2.5-coder-7b-instruct-gguf_q4_k_m | 16 | 4 | 50.0% | 1 | 1.5 | 10259 | 66s |
| defects4j-csv-single-qwen2.5-coder-7b-instruct-gguf_q4_k_m | 16 | 2 | 50.0% | 0 | 1.0 | 2443 | 36s |
| github-agent-nemotron-3-ultra-550b-a55b_free | 12 | 9 | 100.0% | 0 | 1.1 | 8548 | 176s |
| github-agent-qwen2.5-coder-7b-instruct-gguf_q4_k_m | 12 | 3 | 33.3% | 0 | 3.3 | 8569 | 82s |
| github-single-qwen2.5-coder-7b-instruct-gguf_q4_k_m | 12 | 1 | 14.3% | 1 | 1.0 | 2802 | 74s |

## Retrieval (fixed class found)

| Retriever | Bugs | Top 1 | Top 3 | Avg context tokens |
|---|---|---|---|---|
| BM25_ONLY | 26 | 12 | 22 | 2292 |
| EMBEDDING_ONLY | 26 | 15 | 22 | 2278 |
| EMBEDDING_TOP1_NEIGHBOURS | 26 | 15 | 19 | 1993 |
| HYBRID_GRAPH | 26 | 13 | 23 | 2422 |

## Retrieval by report type (top 3)

| Report type | Retriever | Bugs | Top 3 |
|---|---|---|---|
| NAMES_CODE | BM25_ONLY | 20 | 17 |
| NAMES_CODE | EMBEDDING_ONLY | 20 | 18 |
| NAMES_CODE | EMBEDDING_TOP1_NEIGHBOURS | 20 | 15 |
| NAMES_CODE | HYBRID_GRAPH | 20 | 18 |
| NATURAL_LANGUAGE | BM25_ONLY | 3 | 2 |
| NATURAL_LANGUAGE | EMBEDDING_ONLY | 3 | 2 |
| NATURAL_LANGUAGE | EMBEDDING_TOP1_NEIGHBOURS | 3 | 1 |
| NATURAL_LANGUAGE | HYBRID_GRAPH | 3 | 2 |
| STACK_TRACE | BM25_ONLY | 3 | 3 |
| STACK_TRACE | EMBEDDING_ONLY | 3 | 2 |
| STACK_TRACE | EMBEDDING_TOP1_NEIGHBOURS | 3 | 3 |
| STACK_TRACE | HYBRID_GRAPH | 3 | 3 |

