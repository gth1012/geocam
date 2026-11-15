'use strict';
// AGP 8 compatibility for the locked legacy HTTP plugin. No runtime HTTP setting changes.
const fs=require('fs'),path=require('path'),crypto=require('crypto');
const root=path.resolve(__dirname,'..');
const moduleRoot=path.join(root,'node_modules/@capacitor-community/http/android');
const gradlePath=path.join(moduleRoot,'build.gradle'),manifestPath=path.join(moduleRoot,'src/main/AndroidManifest.xml');
let gradle=fs.readFileSync(gradlePath,'utf8'),manifest=fs.readFileSync(manifestPath,'utf8');
const gm=gradle.match(/\bnamespace\s*(?:=\s*)?["']([^"']+)["']/),tag=manifest.match(/<manifest\b[^>]*>/);
if(!tag)throw Error('HTTP_PLUGIN_MANIFEST_TAG_NOT_FOUND');
const pm=tag[0].match(/\bpackage\s*=\s*["']([^"']+)["']/);
const namespace=gm?gm[1]:pm?pm[1]:null;
if(!namespace||!/^\w+(?:\.\w+)+$/.test(namespace))throw Error('HTTP_PLUGIN_NAMESPACE_INVALID');
if(gm&&pm&&gm[1]!==pm[1])throw Error('HTTP_PLUGIN_NAMESPACE_PACKAGE_MISMATCH');
if(!gm){if(!/\bandroid\s*\{/.test(gradle))throw Error('HTTP_PLUGIN_ANDROID_BLOCK_NOT_FOUND');gradle=gradle.replace(/\bandroid\s*\{/,m=>m+'\n    namespace '+JSON.stringify(namespace));}
manifest=manifest.replace(/<manifest\b[^>]*>/,m=>m.replace(/\s+package\s*=\s*(["'])[^"']+\1/,''));
fs.writeFileSync(gradlePath,gradle);fs.writeFileSync(manifestPath,manifest);
console.log(JSON.stringify({status:'LOCKED_HTTP_PLUGIN_NAMESPACE_READY',namespace,scope:'Dependency build namespace only; app ID and HTTP behavior unchanged'}));
