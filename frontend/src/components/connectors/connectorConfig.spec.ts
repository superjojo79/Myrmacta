import { describe, expect, it } from 'vitest'
import {
  configFromFormValues,
  defaultsFromSchema,
  formValuesFromConfig,
  ingressUrlFor,
  invalidJsonFields,
  schemaOf,
} from './connectorConfig'
import type { ConfigField, ConnectorDefinition } from '@/api/admin'

const httpRestSchema: ConfigField[] = [
  {
    name: 'webhookAuthType',
    label: 'Webhook auth',
    type: 'SELECT',
    required: true,
    defaultValue: 'HMAC_SHA256',
    options: ['HMAC_SHA256', 'SHARED_SECRET_TOKEN'],
  },
  {
    name: 'webhookSecret',
    label: 'Webhook secret',
    type: 'PASSWORD',
    required: true,
  },
  {
    name: 'processKey',
    label: 'Process key',
    type: 'STRING',
    required: true,
  },
  {
    name: 'authHeaderValue',
    label: 'Authorization header value',
    type: 'PASSWORD',
    required: false,
  },
  {
    name: 'timeoutSeconds',
    label: 'Timeout',
    type: 'INTEGER',
    required: false,
    defaultValue: '5',
  },
  {
    name: 'verifyTls',
    label: 'Verify TLS',
    type: 'BOOLEAN',
    required: false,
  },
]

describe('defaultsFromSchema', () => {
  it('uses defaultValue, SELECT first option, BOOLEAN false, and empty string otherwise', () => {
    const values = defaultsFromSchema(httpRestSchema)
    expect(values.webhookAuthType).toBe('HMAC_SHA256')
    expect(values.webhookSecret).toBe('')
    expect(values.processKey).toBe('')
    expect(values.authHeaderValue).toBe('')
    expect(values.timeoutSeconds).toBe(5)
    expect(values.verifyTls).toBe(false)
  })

  it('picks the first SELECT option when required and no defaultValue', () => {
    const schema: ConfigField[] = [
      {
        name: 'mode',
        label: 'Mode',
        type: 'SELECT',
        required: true,
        options: ['A', 'B'],
      },
    ]
    expect(defaultsFromSchema(schema).mode).toBe('A')
  })

  it('falls back to empty string when INTEGER defaultValue is not numeric', () => {
    const schema: ConfigField[] = [
      { name: 'n', label: 'N', type: 'INTEGER', required: false, defaultValue: 'nope' },
    ]
    expect(defaultsFromSchema(schema).n).toBe('')
  })
})

describe('configFromFormValues', () => {
  it('coerces INTEGER to number and BOOLEAN to boolean', () => {
    const config = configFromFormValues(httpRestSchema, {
      webhookAuthType: 'SHARED_SECRET_TOKEN',
      webhookSecret: 'a-very-long-secret',
      processKey: 'pk',
      authHeaderValue: '',
      timeoutSeconds: '12',
      verifyTls: true,
    })
    expect(config).toEqual({
      webhookAuthType: 'SHARED_SECRET_TOKEN',
      webhookSecret: 'a-very-long-secret',
      processKey: 'pk',
      timeoutSeconds: 12,
      verifyTls: true,
    })
  })

  it('omits blank optional strings and empty optional integers', () => {
    const config = configFromFormValues(httpRestSchema, {
      webhookAuthType: 'HMAC_SHA256',
      webhookSecret: 'secret',
      processKey: 'pk',
      authHeaderValue: '',
      timeoutSeconds: '',
      verifyTls: false,
    })
    expect(config).not.toHaveProperty('authHeaderValue')
    expect(config).not.toHaveProperty('timeoutSeconds')
    expect(config.verifyTls).toBe(false)
  })

  it('omits non-numeric INTEGER values', () => {
    const schema: ConfigField[] = [
      { name: 'n', label: 'N', type: 'INTEGER', required: false },
    ]
    expect(configFromFormValues(schema, { n: 'abc' })).toEqual({})
  })

  it('returns empty object for an empty schema', () => {
    expect(configFromFormValues([], { leftover: 'x' })).toEqual({})
  })

  it('keeps INTEGER values that are already numbers', () => {
    const schema: ConfigField[] = [{ name: 'n', label: 'N', type: 'INTEGER', required: true }]
    expect(configFromFormValues(schema, { n: 7 })).toEqual({ n: 7 })
  })

  it('treats null string values as empty optional fields', () => {
    const schema: ConfigField[] = [{ name: 's', label: 'S', type: 'STRING', required: false }]
    expect(configFromFormValues(schema, { s: null as unknown as string })).toEqual({})
  })

  it('omits cleared optional fields on creation and sends null for non-secret ones when editing (#326)', () => {
    const schema: ConfigField[] = [
      { name: 'processKey', label: 'Process key', type: 'STRING', required: true },
      { name: 'label', label: 'Label', type: 'STRING', required: false },
      { name: 'url', label: 'URL', type: 'URL', required: false },
      { name: 'timeoutSeconds', label: 'Timeout', type: 'INTEGER', required: false },
      { name: 'mapping', label: 'Mapping', type: 'JSON', required: false },
      { name: 'webhookSecret', label: 'Secret', type: 'PASSWORD', required: false },
      { name: 'privateKey', label: 'Private key', type: 'SECRET_TEXTAREA', required: false },
      { name: 'mode', label: 'Mode', type: 'SELECT', required: false, options: ['A', 'B'] },
    ]
    const values = {
      processKey: 'pk',
      label: '',
      url: '',
      timeoutSeconds: '',
      mapping: '',
      webhookSecret: '',
      privateKey: '',
      mode: '',
    }
    expect(configFromFormValues(schema, values)).toEqual({ processKey: 'pk' })
    expect(configFromFormValues(schema, values, true)).toEqual({
      processKey: 'pk',
      label: null,
      url: null,
      timeoutSeconds: null,
      mapping: null,
      mode: null,
    })
  })

  it('never turns a masked or cleared secret into a deletion when editing (#326)', () => {
    const schema: ConfigField[] = [
      { name: 'webhookSecret', label: 'Secret', type: 'PASSWORD', required: false },
      { name: 'privateKey', label: 'Private key', type: 'SECRET_TEXTAREA', required: false },
      { name: 'mapping', label: 'Mapping', type: 'JSON', required: false },
    ]
    const config = configFromFormValues(
      schema,
      { webhookSecret: '********', privateKey: '', mapping: '' },
      true,
    )
    expect(config.webhookSecret).toBe('********')
    expect(config).not.toHaveProperty('privateKey')
    expect(config.mapping).toBeNull()
  })
})

describe('JSON structured fields (#326)', () => {
  const eboxSchema: ConfigField[] = [
    { name: 'processKey', label: 'Process key', type: 'STRING', required: true },
    { name: 'mapping', label: 'Mapping', type: 'JSON', required: false },
    { name: 'defaultFields', label: 'Valeurs par défaut', type: 'JSON', required: false },
  ]

  it('sends JSON fields as objects, never as strings', () => {
    const config = configFromFormValues(eboxSchema, {
      processKey: 'pk',
      mapping: '{"fields":{"objet":"$.objet"},"variables":{"montant":"$.montant"}}',
      defaultFields: ' {"canal":"EBOX"} ',
    })
    expect(config).toEqual({
      processKey: 'pk',
      mapping: { fields: { objet: '$.objet' }, variables: { montant: '$.montant' } },
      defaultFields: { canal: 'EBOX' },
    })
  })

  it('omits blank optional JSON fields', () => {
    expect(
      configFromFormValues(eboxSchema, { processKey: 'pk', mapping: '  ', defaultFields: '' }),
    ).toEqual({ processKey: 'pk' })
  })

  it('flags invalid JSON, arrays and primitives and refuses to convert them', () => {
    for (const invalid of ['{oops', '["a"]', '"text"', '42', 'null']) {
      const values = { processKey: 'pk', mapping: invalid, defaultFields: '' }
      expect(invalidJsonFields(eboxSchema, values)).toEqual(['mapping'])
      expect(() => configFromFormValues(eboxSchema, values)).toThrow(/mapping must be a JSON object/)
    }
    expect(
      invalidJsonFields(eboxSchema, {
        processKey: 'pk',
        mapping: '{"fields":{}}',
        defaultFields: '{ "canal": "EBOX" }',
      }),
    ).toEqual([])
  })

  it('reopens an existing connector config and saves the same object values', () => {
    const existing = {
      processKey: 'pk',
      mapping: { fields: { objet: '$.objet' }, variables: { montant: '$.montant' } },
      defaultFields: { canal: 'EBOX', source: 'eBox' },
    }
    const form = formValuesFromConfig(eboxSchema, existing)
    expect(form.mapping).toBe(JSON.stringify(existing.mapping, null, 2))
    expect(form.defaultFields).toBe(JSON.stringify(existing.defaultFields, null, 2))
    expect(configFromFormValues(eboxSchema, form)).toEqual(existing)
  })

  it('restores scalar form values and keeps masked secrets untouched', () => {
    const schema: ConfigField[] = [
      { name: 'webhookSecret', label: 'Secret', type: 'PASSWORD', required: true },
      { name: 'timeoutSeconds', label: 'Timeout', type: 'INTEGER', required: false, defaultValue: '5' },
      { name: 'verifyTls', label: 'Verify TLS', type: 'BOOLEAN', required: false },
    ]
    const existing = { webhookSecret: '********', timeoutSeconds: 12, verifyTls: true }
    const form = formValuesFromConfig(schema, existing)
    expect(form).toEqual({ webhookSecret: '********', timeoutSeconds: 12, verifyTls: true })
    expect(configFromFormValues(schema, form)).toEqual(existing)
  })
})

describe('schemaOf', () => {
  const definitions: ConnectorDefinition[] = [
    { type: 'http-rest', label: 'HTTP', configSchema: httpRestSchema },
    { type: 'smtp', label: 'SMTP', configSchema: [] },
  ]

  it('returns the matching configSchema', () => {
    expect(schemaOf(definitions, 'http-rest')).toEqual(httpRestSchema)
    expect(schemaOf(definitions, 'smtp')).toEqual([])
  })

  it('returns empty list for unknown or missing type', () => {
    expect(schemaOf(definitions, 'nope')).toEqual([])
    expect(schemaOf(definitions, undefined)).toEqual([])
  })
})

describe('ingressUrlFor', () => {
  const origin = 'https://example.com'
  const tenantBase = '/acme'

  it('builds the tenant-prefixed webhook URL for http-rest', () => {
    expect(
      ingressUrlFor({ id: 'c-1', connectorType: 'http-rest' }, origin, tenantBase),
    ).toEqual({
      kind: 'webhook',
      method: 'POST',
      url: 'https://example.com/acme/api/webhooks/c-1',
    })
  })

  it('builds the callback URL for flowable-callback', () => {
    expect(
      ingressUrlFor({ id: 'cb-9', connectorType: 'flowable-callback' }, origin, tenantBase),
    ).toEqual({
      kind: 'callback',
      method: 'POST',
      url: 'https://example.com/acme/api/callbacks/cb-9',
    })
  })

  it('omits the tenant prefix when apiBase is empty', () => {
    expect(ingressUrlFor({ id: 'c-1', connectorType: 'http-rest' }, origin, '')).toEqual({
      kind: 'webhook',
      method: 'POST',
      url: 'https://example.com/api/webhooks/c-1',
    })
  })

  it('returns null for a service-only http-rest instance (webhookEnabled false)', () => {
    expect(
      ingressUrlFor(
        { id: 'c-1', connectorType: 'http-rest', config: { webhookEnabled: false } },
        origin,
        tenantBase,
      ),
    ).toBeNull()
    expect(
      ingressUrlFor(
        { id: 'c-1', connectorType: 'http-rest', config: { webhookEnabled: 'false' } },
        origin,
        tenantBase,
      ),
    ).toBeNull()
    expect(
      ingressUrlFor(
        { id: 'c-1', connectorType: 'http-rest', config: { webhookEnabled: true } },
        origin,
        tenantBase,
      )?.url,
    ).toBe('https://example.com/acme/api/webhooks/c-1')
  })

  it('returns null for types without an HTTP ingress endpoint', () => {
    expect(ingressUrlFor({ id: 's1', connectorType: 'smtp' }, origin, tenantBase)).toBeNull()
    expect(
      ingressUrlFor({ id: 'd1', connectorType: 'document-storage' }, origin, tenantBase),
    ).toBeNull()
    expect(ingressUrlFor({ id: 'j1', connectorType: 'scheduler' }, origin, tenantBase)).toBeNull()
    expect(
      ingressUrlFor({ id: 'g1', connectorType: 'flowable-signal' }, origin, tenantBase),
    ).toBeNull()
  })
})
