// Native Langfuse code evaluator. The worker calls evaluate(ctx), without imports.
function evaluate(ctx) {
  const output = typeof ctx.observation.output === 'string'
    ? ctx.observation.output : JSON.stringify(ctx.observation.output ?? '');
  const words = output.trim().split(/\s+/).filter(Boolean).length;
  return { scores: [
    { name: 'managed.has_support_path', dataType: 'BOOLEAN',
      value: /support|help centre|help center|contact/i.test(output) ? 1 : 0,
      comment: 'Deterministic check for an official support next step.' },
    { name: 'managed.concise', dataType: 'BOOLEAN', value: words > 0 && words <= 180 ? 1 : 0,
      comment: 'Nonempty reply within the 180-word limit.' },
    { name: 'managed.word_count', dataType: 'NUMERIC', value: words,
      comment: 'Length metric; this is not a correctness judgment.' },
  ] };
}
