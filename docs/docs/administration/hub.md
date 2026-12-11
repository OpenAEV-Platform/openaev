# XTM Hub

This page explains how to connect your OpenAEV platform to the XTM Hub, and how to disconnect it. Once connected, you can deploy pre-built Threat Arsenal Actions and Scenarios from the XTM Hub in one click.

## Connect your platform

1. Go to **Settings > Filigran Experience**. You need the `Manage tenant settings` capability.
2. Click **Connect to XTM Hub**, then **Continue**. A new tab opens on the XTM Hub.
3. Log in to the XTM Hub and choose the organization to connect your platform to.
4. Confirm the connection. You are sent back to OpenAEV, and the XTM Hub administrators are informed that a platform is connected.

## Disconnect your platform

In **Settings > Filigran Experience**, click **Disconnect XTM Hub**. This removes the link between OpenAEV and the XTM Hub. You can connect again at any time: the platform is connected to the same organization.

## Connectivity check

OpenAEV regularly checks the connection to the XTM Hub. Each check also sends the platform edition (Community or Enterprise), so XTM Hub shows the right edition after you activate or remove a license, without registering again. If the check fails, the status shows **Connectivity lost** and the platform and Tenant administrators receive an email.

## News feed

Once your platform is connected, the XTM Hub sends it its news: blogposts, GitHub releases and the Scenarios the XTM Hub shares. The news feed is available on every platform, there is nothing to enable.

- **Top bar**: the megaphone icon opens the news feed. A counter shows how many items you have not read yet. The icon is also shown on a platform that is not connected, without a counter.
- **Notifications**: unread items appear as notifications when you log in, then as they arrive. You can dismiss them one by one or all at once.
- **News feed page**: the **Blogpost** and **Last releases** tabs list the items, and visiting a tab marks the items it shows as read. A tab only appears when the XTM Hub provides this type of item.
- **Settings**: in the **Settings** tab, each user chooses the types of items they are notified about.

If your platform is not connected, the news feed page invites you to connect it, and administrators with the `Manage tenant settings` capability also see a banner with the same invitation. Users without this capability are asked to contact an administrator.

## What's next?

- [Import from XTM Hub](../usage/build/scenario/scenario.md#import-from-xtm-hub) -- Import Scenarios from the XTM Hub
- [Configuration](../reference/deployment/configuration.md) -- XTM Hub connection parameters
