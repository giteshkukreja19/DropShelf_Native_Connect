#!/usr/bin/env python3
"""Locally verify a candidate against the fixed production key. Never activates it."""
import argparse, importlib.util, json, pathlib
from engine_asset import PRODUCTION_RAW_SHA256
ROOT=pathlib.Path(__file__).resolve().parents[1]
if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('package',type=pathlib.Path)
    p.add_argument('--expected-version',required=True)
    p.add_argument('--minimum-version',required=True,help='max(installed, highest accepted), from trusted local records')
    a=p.parse_args()
    spec=importlib.util.spec_from_file_location('verify_package',ROOT/'integration/verify_package.py')
    v=importlib.util.module_from_spec(spec);spec.loader.exec_module(v)
    meta,digest=v.verify(a.package,ROOT/'integration/trust/connect-public.pem',a.expected_version,a.minimum_version,PRODUCTION_RAW_SHA256)
    print(json.dumps({'metadata':meta,'releaseMetadataSHA256':digest,'activationAllowed':False},indent=2))
