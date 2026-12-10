# Use JSON:API standards to import/export entities

> Source: [Notion — Use JSON:API standards to import/export entities](https://app.notion.com/p/2818fce17f2a80488e2cc5a706cca1e3) · Area: Back-end · Status: Mandatory · Decided: 2025-10-03

## Goal

A **major development** now supports **import and export in JSON format**.

**All future development must use this approach** so the code stays consistent and maintainable.

## Standard to use

- Use the **JSON:API** specification as the only reference for serializing and deserializing entities.
- Follow this example: [`openaev-api/.../api/custom_dashboard`](https://github.com/OpenAEV-Platform/openaev/tree/release/current/openaev-api/src/main/java/io/openaev/api/custom_dashboard).
- Use the **shared JSON:API import/export module**: [`openaev-model/.../jsonapi`](https://github.com/OpenAEV-Platform/openaev/tree/release/current/openaev-model/src/main/java/io/openaev/jsonapi).

## Golden rule

**All future import/export development must reuse the existing JSON:API implementation.**
