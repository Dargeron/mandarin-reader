'use strict';

/**
 * What the Engines screen says about each one. Facts are from the providers' own pages, December 2026.
 * "place" is about use from mainland China without a VPN; it says "not confirmed" where nothing official was found.
 */
const ENGINE_NOTES = {
  'gemini-lite': {
    cost: 'Free, no card needed',
    limits: 'Google shows your exact limits in AI Studio. Users report about 500 requests a day and 10 to 15 a minute. An episode takes 5 or 6 requests.',
    quality: 'Good, natural subtitles. The best first choice.',
    place: 'Not available from mainland China or Hong Kong.',
    privacy: 'On the free tier Google may use your text to improve its products.',
    link: ['gemini', 'Get a key in Google AI Studio']
  },
  gemini: {
    cost: 'Free, no card needed',
    limits: 'Users report only about 20 requests a day and 5 a minute. That is about four episodes a day.',
    quality: 'Better than Flash-Lite with wordplay and long dialogue.',
    place: 'Not available from mainland China or Hong Kong.',
    privacy: 'On the free tier Google may use your text to improve its products.',
    link: ['gemini', 'Get a key in Google AI Studio']
  },
  mistral: {
    cost: 'Free tier for trying the API; a phone number may be asked for',
    limits: 'Mistral’s help page gives 1 request a second and 500,000 tokens a minute. Your account page shows the current limits.',
    quality: 'Sound. Chinese is not its strongest language.',
    place: 'Not confirmed for mainland China.',
    privacy: 'Your text may be used for training unless you opt out in the admin panel.',
    link: ['mistral', 'Get a key from Mistral']
  },
  groq: {
    cost: 'Free, no card needed',
    limits: '100 requests, 200,000 tokens a day and 8,000 tokens a minute. That is about 9 episodes a day, at an estimated three to five minutes each.',
    quality: 'Good. Qwen is a Chinese model with a strong grasp of dialogue.',
    place: 'Not confirmed for mainland China.',
    privacy: 'See Groq’s terms.',
    link: ['groq', 'Get a key from Groq']
  },
  cloudflare: {
    cost: 'Free allowance every day on any Cloudflare account',
    limits: '10,000 neurons a day, back at 00:00 UTC. That is about 25 episodes.',
    quality: 'Good. The same model as Gemma in your translator app.',
    place: 'Not confirmed for mainland China.',
    privacy: 'See Cloudflare’s Workers AI terms.',
    account: true,
    keyHint: 'Create an API token that has the Workers AI permission.',
    link: ['cloudflare', 'Create a token at Cloudflare']
  },
  zhipu: {
    cost: 'Free model; the account needs a phone number',
    limits: 'No daily limit is published. Reported to allow only one request at a time, so it is steady but slower.',
    quality: 'Good. A Chinese model.',
    place: 'A mainland Chinese service, so it works there without a VPN.',
    privacy: 'See Zhipu’s terms.',
    link: ['zhipu', 'Get a key from Zhipu']
  },
  openrouter: {
    cost: 'Free models; no card needed',
    limits: '20 requests a minute and 50 a day, or 1,000 a day once you have ever bought $10 of credit. Failed requests count too.',
    quality: 'Depends on the model. Free models come and go, so the model name may need changing.',
    place: 'Not confirmed for mainland China.',
    privacy: 'Depends on who runs the model. Some keep your text for training.',
    link: ['openrouter', 'Get a key from OpenRouter']
  },
  luna: {
    cost: 'Paid: $0.10 per million tokens in and $0.50 out, well under one cent an episode. Subscription credits may cover it.',
    limits: 'High. Several requests run at once, so this is the fastest choice.',
    quality: 'Very good.',
    place: 'Not offered in mainland China.',
    privacy: 'OpenAI does not train on API text unless you allow it.',
    link: ['luna', 'Get a key from OpenAI'],
    more: ['luna-credits', 'Use subscription credits']
  },
  custom: {
    cost: 'Whatever your provider charges',
    limits: 'For any service that follows OpenAI’s chat format, such as Cerebras or Alibaba’s Qwen.',
    quality: 'Depends on the model.',
    place: 'Depends on the service.',
    privacy: 'Depends on the service.',
    url: true
  },
  device: {
    cost: 'Free, no account',
    limits: 'None. Works offline after one download of about 30 MB.',
    quality: 'Understandable but plain. It misses tone, idioms and context, so use it when nothing else is to hand.',
    place: 'Works anywhere once the model is here. The download comes from Google.',
    privacy: 'Nothing leaves the tablet.'
  }
};

if (typeof module === 'object') module.exports = { ENGINE_NOTES };
