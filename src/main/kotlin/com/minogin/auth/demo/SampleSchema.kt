package com.minogin.auth.demo

import com.minogin.auth.schema.SchemaParser

/** The Google-Docs sample schema, loaded from `resources/sample.auth`. */
val SAMPLE_SCHEMA = SchemaParser.parseResource("/sample.auth")
