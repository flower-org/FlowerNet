# Comparison

Baseline: baseline-19091ce, commit 19091ce665d844a63bfb20a407079fab1ae08c2e, started 2026-12-29T18:43:43.785688170
Current: phase2, commit 19091ce665d844a63bfb20a407079fab1ae08c2e, started 2026-12-29T20:25:05.773613186

Change is current against baseline; **bold** marks a change of 10% or more for the better, _italics_ 10% or more for the worse. Single runs vary; check `runs` in results.json before reading much into a small change.

## off-sustained

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 2,000 | 2,000 | +0% |
| Decision p50 ms | 0.174 | 0.170 | -2% |
| Decision p95 ms | 1.3 | 0.403 | **-69%** |
| Decision p99 ms | 3.5 | 2.0 | **-44%** |
| Decision max ms | 13.6 | 8.3 | **-39%** |
| FX wait p99 ms | 138 | 70.9 | **-49%** |
| FX wait max ms | 163 | 97.0 | **-40%** |
| FX recovery ms | 117 | 40.4 | **-66%** |
| Process cores | 0.968 | 1.1 | _+13%_ |
| FX thread core | 0.096 | 0.085 | **-11%** |
| Decider core | 0.152 | 0.137 | -10% |
| GC+JIT cores | 0.553 | 0.626 | _+13%_ |
| Alloc MB/s | 11.6 | 9.0 | **-23%** |
| Alloc B/packet | 5,799 | 4,474 | **-23%** |
| Alloc B/packet incl. recovery | 5,809 | 4,476 | **-23%** |
| FX queue barrier ms | 17.4 | 18.0 | +3% |
| Peak heap MB | 71.1 | 63.3 | **-11%** |
| Retained heap MB | 24.7 | 25.2 | +2% |
| GC pauses | 4.0 | 4.0 | +0% |
| GC max pause ms | 4.0 | 5.0 | _+25%_ |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## off-burst

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 7,996 | 7,999 | +0% |
| Decision p50 ms | 0.204 | 0.156 | **-24%** |
| Decision p95 ms | 58.4 | 28.7 | **-51%** |
| Decision p99 ms | 81.1 | 67.7 | **-16%** |
| Decision max ms | 87.6 | 77.9 | **-11%** |
| FX wait p99 ms | 413 | 45.3 | **-89%** |
| FX wait max ms | 428 | 65.9 | **-85%** |
| FX recovery ms | 73.9 | 30.9 | **-58%** |
| Process cores | 1.7 | 1.8 | +4% |
| FX thread core | 0.263 | 0.085 | **-68%** |
| Decider core | 0.277 | 0.238 | **-14%** |
| GC+JIT cores | 0.919 | 1.2 | _+25%_ |
| Alloc MB/s | 47.5 | 33.5 | **-29%** |
| Alloc B/packet | 5,935 | 4,188 | **-29%** |
| Alloc B/packet incl. recovery | 5,984 | 4,189 | **-30%** |
| FX queue barrier ms | 70.9 | 3.9 | **-94%** |
| Peak heap MB | 150 | 67.4 | **-55%** |
| Retained heap MB | 24.7 | 25.2 | +2% |
| GC pauses | 6.0 | 7.0 | _+17%_ |
| GC max pause ms | 7.0 | 8.0 | _+14%_ |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## off-max

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 34,095 | 52,847 | **+55%** |
| Decision p50 ms | 85.5 | 57.6 | **-33%** |
| Decision p95 ms | 167 | 102 | **-39%** |
| Decision p99 ms | 209 | 158 | **-24%** |
| Decision max ms | 254 | 219 | **-14%** |
| FX wait p99 ms | 3,928 | 102 | **-97%** |
| FX wait max ms | 3,941 | 127 | **-97%** |
| FX recovery ms | 3,833 | 4.4 | **-100%** |
| Process cores | 3.8 | 3.6 | -5% |
| FX thread core | 0.693 | 0.198 | **-71%** |
| Decider core | 0.930 | 0.983 | +6% |
| GC+JIT cores | 1.5 | 1.7 | _+12%_ |
| Alloc MB/s | 180 | 216 | _+20%_ |
| Alloc B/packet | 5,322 | 4,023 | **-24%** |
| Alloc B/packet incl. recovery | 6,017 | 4,023 | **-33%** |
| FX queue barrier ms | 3,820 | 0.700 | **-100%** |
| Peak heap MB | 324 | 178 | **-45%** |
| Retained heap MB | 29.5 | 31.7 | +7% |
| GC pauses | 15.0 | 19.0 | _+27%_ |
| GC max pause ms | 58.0 | 9.0 | **-84%** |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## stats50-sustained

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 2,000 | 2,000 | -0% |
| Decision p50 ms | 0.177 | 0.172 | -3% |
| Decision p95 ms | 1.4 | 1.0 | **-25%** |
| Decision p99 ms | 4.1 | 3.8 | -7% |
| Decision max ms | 15.4 | 57.8 | _+276%_ |
| FX wait p99 ms | 135 | 102 | **-24%** |
| FX wait max ms | 166 | 136 | **-18%** |
| FX recovery ms | 33.4 | 25.1 | **-25%** |
| Process cores | 1.9 | 2.0 | +6% |
| FX thread core | 0.342 | 0.300 | **-12%** |
| Decider core | 0.171 | 0.135 | **-21%** |
| GC+JIT cores | 1.1 | 1.3 | _+11%_ |
| Alloc MB/s | 28.2 | 37.3 | _+32%_ |
| Alloc B/packet | 14,080 | 18,636 | _+32%_ |
| Alloc B/packet incl. recovery | 14,105 | 18,662 | _+32%_ |
| FX queue barrier ms | 18.7 | 14.4 | **-23%** |
| Peak heap MB | 185 | 80.4 | **-57%** |
| Retained heap MB | 27.5 | 27.5 | +0% |
| GC pauses | 4.0 | 11.0 | _+175%_ |
| GC max pause ms | 10.0 | 58.0 | _+480%_ |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## raw50-sustained

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 2,000 | 2,000 | +0% |
| Decision p50 ms | 0.170 | 0.171 | +1% |
| Decision p95 ms | 2.2 | 1.4 | **-35%** |
| Decision p99 ms | 5.7 | 5.0 | **-12%** |
| Decision max ms | 57.6 | 61.5 | +7% |
| FX wait p99 ms | 154 | 75.3 | **-51%** |
| FX wait max ms | 188 | 118 | **-37%** |
| FX recovery ms | 143 | 60.5 | **-58%** |
| Process cores | 2.7 | 2.5 | -5% |
| FX thread core | 0.764 | 0.755 | -1% |
| Decider core | 0.153 | 0.133 | **-13%** |
| GC+JIT cores | 1.5 | 1.4 | -5% |
| Alloc MB/s | 77.5 | 179 | _+131%_ |
| Alloc B/packet | 38,765 | 89,670 | _+131%_ |
| Alloc B/packet incl. recovery | 38,991 | 89,855 | _+130%_ |
| FX queue barrier ms | 30.9 | 17.5 | **-43%** |
| Peak heap MB | 176 | 196 | _+11%_ |
| Retained heap MB | 27.9 | 28.6 | +3% |
| GC pauses | 11.0 | 24.0 | _+118%_ |
| GC max pause ms | 57.0 | 60.0 | +5% |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## stats50-burst

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 7,999 | 7,999 | +0% |
| Decision p50 ms | 0.226 | 0.303 | _+34%_ |
| Decision p95 ms | 112 | 48.7 | **-57%** |
| Decision p99 ms | 120 | 82.9 | **-31%** |
| Decision max ms | 123 | 88.1 | **-29%** |
| FX wait p99 ms | 1,942 | 108 | **-94%** |
| FX wait max ms | 2,014 | 157 | **-92%** |
| FX recovery ms | 894 | 47.2 | **-95%** |
| Process cores | 3.0 | 2.3 | **-24%** |
| FX thread core | 0.727 | 0.192 | **-74%** |
| Decider core | 0.320 | 0.227 | **-29%** |
| GC+JIT cores | 1.6 | 1.6 | +2% |
| Alloc MB/s | 69.2 | 43.1 | **-38%** |
| Alloc B/packet | 8,655 | 5,382 | **-38%** |
| Alloc B/packet incl. recovery | 9,303 | 5,393 | **-42%** |
| FX queue barrier ms | 875 | 20.7 | **-98%** |
| Peak heap MB | 204 | 184 | -10% |
| Retained heap MB | 27.4 | 28.2 | +3% |
| GC pauses | 8.0 | 4.0 | **-50%** |
| GC max pause ms | 12.0 | 59.0 | _+392%_ |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## raw50-burst

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 7,999 | 7,999 | -0% |
| Decision p50 ms | 0.539 | 0.400 | **-26%** |
| Decision p95 ms | 272 | 77.7 | **-71%** |
| Decision p99 ms | 278 | 82.2 | **-70%** |
| Decision max ms | 283 | 85.7 | **-70%** |
| FX wait p99 ms | 1,529 | 66.6 | **-96%** |
| FX wait max ms | 1,579 | 106 | **-93%** |
| FX recovery ms | 1,162 | 77.6 | **-93%** |
| Process cores | 3.1 | 2.4 | **-20%** |
| FX thread core | 0.738 | 0.354 | **-52%** |
| Decider core | 0.330 | 0.230 | **-30%** |
| GC+JIT cores | 1.7 | 1.6 | -1% |
| Alloc MB/s | 62.0 | 76.1 | _+23%_ |
| Alloc B/packet | 7,746 | 9,516 | _+23%_ |
| Alloc B/packet incl. recovery | 8,250 | 9,621 | _+17%_ |
| FX queue barrier ms | 1,094 | 33.4 | **-97%** |
| Peak heap MB | 198 | 204 | +3% |
| Retained heap MB | 27.0 | 28.4 | +5% |
| GC pauses | 5.0 | 6.0 | _+20%_ |
| GC max pause ms | 15.0 | 12.0 | **-20%** |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## both50-sustained

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 2,000 | 2,000 | +0% |
| Decision p50 ms | 0.177 | 0.174 | -2% |
| Decision p95 ms | 2.2 | 2.2 | -1% |
| Decision p99 ms | 5.0 | 5.7 | _+14%_ |
| Decision max ms | 16.4 | 60.2 | _+268%_ |
| FX wait p99 ms | 203 | 69.0 | **-66%** |
| FX wait max ms | 230 | 101 | **-56%** |
| FX recovery ms | 126 | 57.1 | **-55%** |
| Process cores | 3.0 | 2.8 | -5% |
| FX thread core | 0.806 | 0.843 | +5% |
| Decider core | 0.178 | 0.135 | **-24%** |
| GC+JIT cores | 1.7 | 1.6 | -8% |
| Alloc MB/s | 73.1 | 175 | _+140%_ |
| Alloc B/packet | 36,570 | 87,606 | _+140%_ |
| Alloc B/packet incl. recovery | 36,830 | 87,761 | _+138%_ |
| FX queue barrier ms | 54.1 | 9.0 | **-83%** |
| Peak heap MB | 101 | 214 | _+111%_ |
| Retained heap MB | 29.8 | 29.7 | -0% |
| GC pauses | 22.0 | 23.0 | +5% |
| GC max pause ms | 12.0 | 60.0 | _+400%_ |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## both50-burst

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 7,999 | 7,997 | -0% |
| Decision p50 ms | 0.291 | 1.0 | _+256%_ |
| Decision p95 ms | 216 | 105 | **-52%** |
| Decision p99 ms | 234 | 115 | **-51%** |
| Decision max ms | 238 | 121 | **-49%** |
| FX wait p99 ms | 4,346 | 99.3 | **-98%** |
| FX wait max ms | 4,401 | 138 | **-97%** |
| FX recovery ms | 4,459 | 140 | **-97%** |
| Process cores | 3.3 | 2.6 | **-21%** |
| FX thread core | 0.865 | 0.385 | **-55%** |
| Decider core | 0.336 | 0.251 | **-25%** |
| GC+JIT cores | 1.7 | 1.9 | _+10%_ |
| Alloc MB/s | 66.7 | 69.6 | +4% |
| Alloc B/packet | 8,341 | 8,705 | +4% |
| Alloc B/packet incl. recovery | 10,498 | 8,783 | **-16%** |
| FX queue barrier ms | 4,382 | 30.8 | **-99%** |
| Peak heap MB | 227 | 199 | **-12%** |
| Retained heap MB | 28.6 | 30.3 | +6% |
| GC pauses | 5.0 | 5.0 | +0% |
| GC max pause ms | 28.0 | 11.0 | **-61%** |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## both50-max

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 26,779 | 41,131 | **+54%** |
| Decision p50 ms | 109 | 70.8 | **-35%** |
| Decision p95 ms | 194 | 139 | **-28%** |
| Decision p99 ms | 254 | 177 | **-30%** |
| Decision max ms | 295 | 316 | +7% |
| FX wait p99 ms | 32,852 | 218 | **-99%** |
| FX wait max ms | 33,105 | 272 | **-99%** |
| FX recovery ms | 33,277 | 126 | **-100%** |
| Process cores | 4.0 | 5.5 | _+36%_ |
| FX thread core | 0.800 | 0.728 | -9% |
| Decider core | 0.936 | 0.955 | +2% |
| GC+JIT cores | 1.9 | 3.3 | _+79%_ |
| Alloc MB/s | 146 | 242 | _+66%_ |
| Alloc B/packet | 5,435 | 5,966 | +10% |
| Alloc B/packet incl. recovery | 10,011 | 5,979 | **-40%** |
| FX queue barrier ms | 33,112 | 31.0 | **-100%** |
| Peak heap MB | 469 | 281 | **-40%** |
| Retained heap MB | 33.3 | 35.2 | +6% |
| GC pauses | 15.0 | 14.0 | -7% |
| GC max pause ms | 90.0 | 59.0 | **-34%** |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## both50-d2000-sustained

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 2,000 | 2,000 | +0% |
| Decision p50 ms | 0.177 | 0.175 | -1% |
| Decision p95 ms | 2.3 | 2.2 | -4% |
| Decision p99 ms | 5.3 | 5.2 | -1% |
| Decision max ms | 34.2 | 15.8 | **-54%** |
| FX wait p99 ms | 231 | 126 | **-45%** |
| FX wait max ms | 255 | 178 | **-30%** |
| FX recovery ms | 104 | 78.9 | **-24%** |
| Process cores | 2.9 | 2.8 | -3% |
| FX thread core | 0.892 | 0.707 | **-21%** |
| Decider core | 0.183 | 0.140 | **-23%** |
| GC+JIT cores | 1.6 | 1.6 | +2% |
| Alloc MB/s | 72.9 | 125 | _+72%_ |
| Alloc B/packet | 36,457 | 62,536 | _+72%_ |
| Alloc B/packet incl. recovery | 36,604 | 62,727 | _+71%_ |
| FX queue barrier ms | 33.4 | 18.0 | **-46%** |
| Peak heap MB | 190 | 208 | +9% |
| Retained heap MB | 30.9 | 29.8 | -4% |
| GC pauses | 9.0 | 15.0 | _+67%_ |
| GC max pause ms | 13.0 | 11.0 | **-15%** |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## both5000-sustained

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 2,000 | 2,000 | +0% |
| Decision p50 ms | 0.175 | 0.163 | -7% |
| Decision p95 ms | 2.3 | 1.2 | **-47%** |
| Decision p99 ms | 17.2 | 6.9 | **-60%** |
| Decision max ms | 60.5 | 58.6 | -3% |
| FX wait p99 ms | 63,608 | 10,127 | **-84%** |
| FX wait max ms | 64,157 | 10,316 | **-84%** |
| FX recovery ms | 64,393 | 7,156 | **-89%** |
| Process cores | 2.1 | 1.9 | -8% |
| FX thread core | 0.944 | 0.969 | +3% |
| Decider core | 0.173 | 0.112 | **-35%** |
| GC+JIT cores | 0.892 | 0.785 | **-12%** |
| Alloc MB/s | 373 | 390 | +4% |
| Alloc B/packet | 186,639 | 194,960 | +4% |
| Alloc B/packet incl. recovery | 997,693 | 275,670 | **-72%** |
| FX queue barrier ms | 64,187 | 7,115 | **-89%** |
| Peak heap MB | 553 | 269 | **-51%** |
| Retained heap MB | 31.2 | 31.8 | +2% |
| GC pauses | 109 | 54.0 | **-50%** |
| GC max pause ms | 60.0 | 58.0 | -3% |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## both50-d2000-burst

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 8,000 | 7,999 | -0% |
| Decision p50 ms | 0.640 | 1.4 | _+115%_ |
| Decision p95 ms | 297 | 152 | **-49%** |
| Decision p99 ms | 319 | 170 | **-47%** |
| Decision max ms | 324 | 175 | **-46%** |
| FX wait p99 ms | 5,117 | 157 | **-97%** |
| FX wait max ms | 5,164 | 218 | **-96%** |
| FX recovery ms | 5,244 | 223 | **-96%** |
| Process cores | 3.2 | 2.5 | **-23%** |
| FX thread core | 0.855 | 0.325 | **-62%** |
| Decider core | 0.353 | 0.249 | **-29%** |
| GC+JIT cores | 1.7 | 1.8 | +7% |
| Alloc MB/s | 65.1 | 59.5 | -9% |
| Alloc B/packet | 8,139 | 7,436 | -9% |
| Alloc B/packet incl. recovery | 10,587 | 7,560 | **-29%** |
| FX queue barrier ms | 5,146 | 66.9 | **-99%** |
| Peak heap MB | 236 | 224 | -5% |
| Retained heap MB | 29.2 | 30.7 | +5% |
| GC pauses | 6.0 | 5.0 | **-17%** |
| GC max pause ms | 59.0 | 13.0 | **-78%** |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## both5000-burst

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 8,000 | 7,998 | -0% |
| Decision p50 ms | 0.278 | 0.157 | **-44%** |
| Decision p95 ms | 340 | 115 | **-66%** |
| Decision p99 ms | 346 | 130 | **-63%** |
| Decision max ms | 351 | 135 | **-62%** |
| FX wait p99 ms | 123,666 | 8,494 | **-93%** |
| FX wait max ms | 123,756 | 8,594 | **-93%** |
| FX recovery ms | — | 7,632 | n/a |
| Process cores | 2.8 | 2.6 | -7% |
| FX thread core | 0.927 | 0.959 | +3% |
| Decider core | 0.341 | 0.238 | **-30%** |
| GC+JIT cores | 1.3 | 1.2 | -6% |
| Alloc MB/s | 283 | 425 | _+50%_ |
| Alloc B/packet | 35,318 | 53,119 | _+50%_ |
| Alloc B/packet incl. recovery | 562,680 | 81,710 | **-85%** |
| FX queue barrier ms | — | 7,571 | n/a |
| Peak heap MB | 560 | 328 | **-41%** |
| Retained heap MB | — | 32.0 | n/a |
| GC pauses | 95.0 | 26.0 | **-73%** |
| GC max pause ms | 60.0 | 60.0 | +0% |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | 3 not drained of 3 | ok | |

## both50-unique-sustained

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 2,000 | 2,000 | +0% |
| Decision p50 ms | 0.174 | 0.166 | -5% |
| Decision p95 ms | 2.0 | 1.6 | **-19%** |
| Decision p99 ms | 6.5 | 5.8 | **-11%** |
| Decision max ms | 61.8 | 60.8 | -2% |
| FX wait p99 ms | 235 | 75.2 | **-68%** |
| FX wait max ms | 305 | 109 | **-64%** |
| FX recovery ms | 164 | 50.9 | **-69%** |
| Process cores | 2.8 | 2.7 | -1% |
| FX thread core | 0.892 | 0.825 | -8% |
| Decider core | 0.176 | 0.123 | **-30%** |
| GC+JIT cores | 1.4 | 1.5 | +4% |
| Alloc MB/s | 69.1 | 175 | _+154%_ |
| Alloc B/packet | 34,570 | 87,706 | _+154%_ |
| Alloc B/packet incl. recovery | 34,875 | 87,841 | _+152%_ |
| FX queue barrier ms | 101 | 21.2 | **-79%** |
| Peak heap MB | 208 | 216 | +4% |
| Retained heap MB | 30.2 | 29.6 | -2% |
| GC pauses | 9.0 | 20.0 | _+122%_ |
| GC max pause ms | 59.0 | 60.0 | +2% |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## autoadd-repeated-sustained

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 2,000 | 2,000 | -0% |
| Decision p50 ms | 0.176 | 0.171 | -3% |
| Decision p95 ms | 2.6 | 2.8 | +8% |
| Decision p99 ms | 52.2 | 41.5 | **-20%** |
| Decision max ms | 63.6 | 61.8 | -3% |
| FX wait p99 ms | 1,212 | 928 | **-23%** |
| FX wait max ms | 1,277 | 1,081 | **-15%** |
| FX recovery ms | 146 | 33.7 | **-77%** |
| Process cores | 2.8 | 3.0 | +7% |
| FX thread core | 0.892 | 0.855 | -4% |
| Decider core | 0.183 | 0.137 | **-25%** |
| GC+JIT cores | 1.6 | 1.8 | _+15%_ |
| Alloc MB/s | 71.6 | 167 | _+133%_ |
| Alloc B/packet | 35,786 | 83,516 | _+133%_ |
| Alloc B/packet incl. recovery | 36,038 | 83,701 | _+132%_ |
| FX queue barrier ms | 55.6 | 9.6 | **-83%** |
| Peak heap MB | 198 | 204 | +3% |
| Retained heap MB | 30.8 | 31.8 | +3% |
| GC pauses | 9.0 | 21.0 | _+133%_ |
| GC max pause ms | 11.0 | 59.0 | _+436%_ |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## autoadd-repeated-burst

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 7,999 | 7,999 | +0% |
| Decision p50 ms | 2.5 | 1.4 | **-45%** |
| Decision p95 ms | 445 | 280 | **-37%** |
| Decision p99 ms | 483 | 288 | **-40%** |
| Decision max ms | 490 | 291 | **-41%** |
| FX wait p99 ms | 6,318 | 1,204 | **-81%** |
| FX wait max ms | 6,384 | 1,274 | **-80%** |
| FX recovery ms | 6,486 | 83.2 | **-99%** |
| Process cores | 3.3 | 2.8 | **-16%** |
| FX thread core | 0.862 | 0.443 | **-49%** |
| Decider core | 0.362 | 0.254 | **-30%** |
| GC+JIT cores | 1.8 | 2.0 | +8% |
| Alloc MB/s | 66.9 | 72.6 | +9% |
| Alloc B/packet | 8,357 | 9,074 | +9% |
| Alloc B/packet incl. recovery | 11,299 | 9,157 | **-19%** |
| FX queue barrier ms | 6,393 | 20.9 | **-100%** |
| Peak heap MB | 246 | 229 | -7% |
| Retained heap MB | 29.9 | 31.8 | +6% |
| GC pauses | 6.0 | 5.0 | **-17%** |
| GC max pause ms | 62.0 | 14.0 | **-77%** |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |

## autoadd-unique-sustained

| Metric | Baseline | Current | Change |
|---|---:|---:|---:|
| Achieved pps | 500 | 500 | +0% |
| Decision p50 ms | 0.346 | 0.296 | **-14%** |
| Decision p95 ms | 3.3 | 2.4 | **-27%** |
| Decision p99 ms | 10.8 | 8.5 | **-21%** |
| Decision max ms | 58.5 | 58.0 | -1% |
| FX wait p99 ms | 17,729 | 10,634 | **-40%** |
| FX wait max ms | 17,883 | 10,780 | **-40%** |
| FX recovery ms | 18,041 | 10,839 | **-40%** |
| Process cores | 2.7 | 2.7 | -2% |
| FX thread core | 0.951 | 0.952 | +0% |
| Decider core | 0.141 | 0.128 | -9% |
| GC+JIT cores | 1.6 | 1.5 | -2% |
| Alloc MB/s | 240 | 319 | _+33%_ |
| Alloc B/packet | 478,944 | 637,706 | _+33%_ |
| Alloc B/packet incl. recovery | 1,808,005 | 1,627,015 | **-10%** |
| FX queue barrier ms | 17,917 | 10,784 | **-40%** |
| Peak heap MB | 253 | 218 | **-14%** |
| Retained heap MB | 29.9 | 29.9 | +0% |
| GC pauses | 46.0 | 44.0 | -4% |
| GC max pause ms | 59.0 | 59.0 | +0% |
| Full GCs | 0.000 | 0.000 | 0% |
| Status | ok | ok | |
