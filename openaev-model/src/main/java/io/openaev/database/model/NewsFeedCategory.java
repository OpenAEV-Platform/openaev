package io.openaev.database.model;

/**
 * The news feed items read, and counted unread, together: the blogposts, the releases, and the
 * resources, which are every other type, including the ones OpenAEV no longer knows. GITHUB_RELEASE
 * gathers both release types: GitHub releases and product releases.
 */
public enum NewsFeedCategory {
  BLOG_POST,
  GITHUB_RELEASE,
  RESOURCE
}
