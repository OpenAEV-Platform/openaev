# Notifiers

A **Notifier** says where a Trigger sends its Notifications. Every Tenant has the built-in in-app Notifier and a
built-in Email Notifier. You can add your own Email and Webhook Notifiers in
**Settings > Customization > Notifiers**. Managing Notifiers requires *Manage tenant settings*.

This page documents the Notifier settings and the templates you can write for them.

## Email Notifiers

| Setting          | Description                                                                                 | Default                          |
|------------------|---------------------------------------------------------------------------------------------|----------------------------------|
| Subject template | Subject of the email, on one line. At most 1,000 characters.                                | `[OpenAEV] ${notification_name}` |
| Body template    | HTML body of the email. At most 100,000 characters. Leave it empty to use the default email. | The default OpenAEV email        |

## Webhook Notifiers

| Setting       | Description                                                                                        | Default                  |
|---------------|----------------------------------------------------------------------------------------------------|--------------------------|
| URL           | The `http` or `https` address to call. By default, it must resolve to a public address.            | None, required           |
| Verb          | The HTTP method: `POST`, `PUT`, `PATCH`, `GET` or `DELETE`.                                        | `POST`                   |
| Headers       | Extra HTTP headers, for example an authorization token.                                            | None                     |
| Body template | JSON body of the call. At most 100,000 characters. Leave it empty to send the default JSON payload. | The default JSON payload |

The default JSON payload is an object with one field per placeholder below, named after it.

## Template placeholders

A template is text with placeholders. OpenAEV replaces each placeholder with its value for the recipient and keeps
the rest of the text as you wrote it.

| Placeholder            | Value                                                     |
|------------------------|-----------------------------------------------------------|
| `${notification_name}` | Name of the Trigger                                       |
| `${notification_type}` | `live` or `digest`                                        |
| `${platform_url}`      | Address of the OpenAEV platform                           |
| `${user_email}`        | Email address of the recipient                            |
| `${user_name}`         | Name of the recipient, or their email address if unset    |
| `${content}`           | The events of the Notification, see below                 |

The value of a placeholder depends on where you use it:

- **Email subject**: plain text. `${content}` gives the titles of the event groups.
- **Email body**: HTML. Values are HTML-escaped, so a name such as `R&D <team>` displays as written.
  `${content}` gives a ready-made HTML list of the events.
- **Webhook body**: JSON. Values are escaped for use inside a JSON string, so write them between quotes.
  `${content}` gives a JSON array: write it without quotes.

When you save a Notifier, OpenAEV rejects a template that uses any other placeholder, a template directive such as
`<#list>` or `<#if>`, or more characters than the limit.

!!! warning "Templates saved by an earlier version"

    Earlier versions accepted template directives. A Notifier saved with one still works, but the directive is
    sent as written and is no longer evaluated. Edit the template to use the placeholders above: the Notifier
    cannot be saved again until you do.

## Example

A webhook body for a chat tool:

```json
{
  "text": "${notification_name} (${notification_type}) for ${user_name}",
  "link": "${platform_url}",
  "events": ${content}
}
```

Each item of `events` has a `title` and a list of `events`, each with `operation`, `message`, `resource_type` and
`resource_id`.

## What's next?

- [Triggers](triggers.md) -- Choose which events a Trigger watches and which Notifiers it uses
- [Notification Center](notification-center.md) -- Review the Notifications you receive in the platform
