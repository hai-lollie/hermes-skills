# Local AI hardware and model fit

Use this when the user asks what a named model would cost to run, whether one of their computers can run it, or how local models compare with hosted models.

## Procedure

1. **Verify the exact model and release state first.** Check the developer's official documentation, official blog and official Hugging Face organization. Distinguish hosted availability from downloadable weights. If weights are unavailable, say local inference is impossible today regardless of hardware; any sizing is only a labelled forecast.
2. **Read the user's machine inventory before asking for specifications.** Read the file named in config `:hardware-inventory` when it is set, then identify the relevant GPU VRAM, system RAM, operating system and, when relevant, CPU and memory bandwidth. Use host records to confirm machine identity, not to invent specifications.
3. **Size the actual quantized artifact, not the parameter count alone.** Prefer official or established quant repositories for file size, then add KV cache, runtime overhead, context and operating-system headroom. For MoE models, total parameters drive weight storage while active parameters mainly affect per-token compute and bandwidth. Never size only from active parameters.
4. **Separate three fit tiers.** Classify each option as fully GPU-resident, GPU plus system-RAM expert offload, or impractical. Combined RAM and VRAM is valid only with a runtime that supports the model and the required offload strategy; it does not imply all-GPU throughput. Treat aggressive 1-bit and 2-bit builds as experiments unless quant-specific quality evidence supports them.
5. **Check runtime support and measured hardware evidence.** New architectures may load only in recent inference engines. Prefer measurements on the same GPU, RAM quantity, quant, context and runtime. Label community runs, estimates and vendor measurements explicitly, and keep the workload attached to any tokens-per-second figure.
6. **Separate speed from model quality.** Compare generation throughput independently from task success. Use official model cards for vendor claims and same-harness independent evaluations when available. Never transfer full-precision benchmark scores to a quantized copy without quant-specific evidence. Top-token agreement, perplexity and benchmark-score retention are different measurements and are not interchangeable.
7. **Price only after feasibility is established.** Use current displayed hardware prices, calculate currency conversions with code, and distinguish US pre-tax cost from Brazilian landed cost. Include storage, UPS, power and cooling exclusions when material. For unreleased models, recommend waiting for weights, working quants and independent benchmarks before buying dedicated hardware.
8. **Report a decision, not a model dump.** Lead with the assumed machine specifications, then a small table of recommended models with quant, fit, speed evidence and role. Add a compact benchmark comparison with its provenance caveat, followed by a practical install order. For consequential work, present local and hosted models as complementary when hosted frontier models still offer better difficult reasoning or long-horizon reliability.

## Comparison rules

- Compare local models with named hosted models on the same benchmark and version whenever possible; a win on one test does not establish overall equivalence.
- Keep benchmark provenance visible when scores come from different vendors or harnesses. Use the table for directional evidence, not a universal ranking.
- Do not call 8-bit quantization full precision; describe it as 8-bit or near-full-precision only when the source supports that wording.
- State when an existing desktop's large system RAM changes the answer. MoE expert offload can make a 24 GB GPU practical for models whose weights are far larger than 24 GB, but context and operating-system headroom still matter.
- Use `grounded-citations` for release status, memory figures, prices and benchmark claims.

## Upgrade selection and pricing

- Establish the machine's primary workload before recommending a GPU class. For a gaming-first desktop, compare gaming performance, driver track and total system value before professional inference features; extra VRAM and ECC do not improve model answers by themselves.
- Treat each GPU edition as a distinct hardware variant. Verify VRAM, memory bandwidth, power limit, cooling and form factor, and never transfer gaming or inference benchmarks between Workstation, Max-Q and Server editions without matching evidence. Use actively cooled cards for ordinary desktops; passive data-center cards expect rack airflow.
- Check gaming evidence against the exact power variant tested. A faster professional workstation card can still be poor gaming value, while a lower-power inference-oriented edition may not reproduce its benchmark results.
- For desktop RAM upgrades, verify motherboard and CPU capacity support plus the board's qualified-vendor list. Prefer one matched, validated kit over combining pairs, and check whether four-module operation lowers memory speed; capacity unlocks larger models while bandwidth governs offload performance.
- Price the exact variant through direct seller pages after fit is established. Use trackers and search snippets only as leads because hardware prices and stock change independently. Record Pix or installment totals, preorder or quote requirements, and stock explicitly; never call an out-of-stock or unconfirmed listing the cheapest available offer.
