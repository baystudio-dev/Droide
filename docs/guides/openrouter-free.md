# OpenRouter Free for the built-in Agent

Open the Agent model menu and choose **Use free AI**. This option also appears in an empty built-in Agent chat that needs a provider. Choose **Continue with OpenRouter**, sign in to your own account in the browser and approve the request. Return to Droide if your browser stays open. You can review the model and permissions before sending a message.

If the browser cannot return to your phone, use the one-time code option. Approve the new request and paste the short-lived authorization code shown by OpenRouter. Keep API keys out of this field.

## Accounts and costs

- **OpenRouter Free** and **OpenRouter** have separate credentials. You can keep an existing manual connection.
- Droide sends prompts and relevant context to OpenRouter and the selected inference provider. Review their data policies before sending sensitive files.
- The free profile uses `openrouter/free` when available. It chooses among eligible published `:free` models if the automatic route is unavailable at sign-in. You can select another eligible model in the picker.
- Droide checks catalog pricing and tool support, restricts requests to chat completions and sets zero price caps for input, output, requests and images. It rejects paid routing overrides. A failed request never triggers a switch to a paid model.
- Free capacity depends on the account and providers. A task can make several requests, including tool follow-ups and summaries. **OpenRouter Free · Account and quota** shows the last daily counter if OpenRouter provides one. The counter can differ from the limits enforced for exempt accounts.
- **Disconnect** removes local access. To revoke the issued API key at OpenRouter, use **Manage keys on OpenRouter** and remove the matching key. The free restriction applies to requests made by this Droide profile. The key itself may have broader account permissions.

## Implementation and checks

Droide uses [PKCE with S256](https://openrouter.ai/docs/guides/overview/auth/oauth). A temporary loopback listener on the phone accepts the browser response. A separate, one-use Android intent can foreground Droide without carrying the authorization code. Pending verifiers use the existing encrypted store and expire after ten minutes. If Android stops Droide, reopen the login panel before retrying the browser return. You may need a new sign-in if the port cannot be recovered.

The public catalog is loaded on demand. Only eligible model capabilities stay in the one-hour in-memory cache. A manual refresh reloads the catalog. Review [free routing](https://openrouter.ai/docs/guides/routing/routers/free-models-router) and [account limits](https://openrouter.ai/docs/api/reference/limits) when updating the integration.

Before distributing a build, test both browser and code sign-in on a device, restart the app, send a harmless request with a read-only tool and verify the model and charge in OpenRouter activity. Disconnect and confirm that any existing manual OpenRouter connection still works.
