"""Automatic wheel and Composer library distribution trials."""
import json
import re
import shutil
from sspks.build.sspks_auto_dependencies import toml


def plan(src):
    manifest = src / 'pyproject.toml'
    php = src / 'composer.json'
    if manifest.is_file() and php.is_file():
        raise ValueError('Competing root package manifests')
    if manifest.is_file():
        doc = toml(manifest.read_text(encoding='utf-8'))
        name = doc.get('project', {}).get('name', '')
        if not re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9._-]*', name):
            raise ValueError('A static Python project name is required')
        return dict(tool='python', image='python', name=name, dir='.',
                    requirements=[doc['project'].get('requires-python', '*')])
    if php.is_file():
        doc = json.loads(php.read_bytes())
        if doc.get('type', 'library') != 'library' or not doc.get('autoload'):
            raise ValueError('A Composer library with declared autoload paths is required')
        return dict(tool='composer', image='php', dir='.',
                    requirements=[doc.get('require', {}).get('php', '*')])


def prepare(ctx):
    staged = ctx.stage()
    shutil.copytree(staged, ctx.deps, dirs_exist_ok=True)


def build(ctx):
    if ctx.plan['tool'] == 'python':
        return ('export SPK_TOOLCHAIN_LOCK="linux/amd64;python=' + ctx.versions['python'] + '"\n'
                '/bin/bash /build-application.sh python wheels /output/verified')
    return r"""
export COMPOSER_HOME=/tmp/composer COMPOSER_DISABLE_NETWORK=1
mkdir /output/verified/lib
if [[ -f /deps/composer.lock ]]; then
    cp /deps/composer.lock composer.lock
elif [[ -f /deps/.sspks-composer.json ]]; then
    cp /deps/.sspks-composer.json composer.json
fi
php /deps/tools/composer install --no-interaction --no-dev --no-plugins --no-scripts --no-progress --optimize-autoloader
cp -R vendor composer.json /output/verified/lib/
php <<'PHP'
<?php
$root = getcwd().'/';
$map = require 'vendor/composer/autoload_classmap.php';
$count = 0;
foreach ($map as $class => $file) {
    if (!str_starts_with($file, $root)) throw new Exception('Untrusted classmap path');
    $path = substr($file, strlen($root));
    if (str_starts_with($path, 'vendor/')) continue;
    if (realpath($file) !== $file || !str_ends_with($path, '.php')) throw new Exception('Invalid library entry');
    $dest = '/output/verified/lib/'.$path;
    if (!is_dir(dirname($dest))) mkdir(dirname($dest), 0755, true);
    if (!copy($file, $dest)) throw new Exception('Cannot package class');
    $count++;
}
if (!$count) throw new Exception('No source classes');
echo "Packaged $count autoloaded classes\n";
PHP
find /output/verified/lib -name '*.php' -print0 | xargs -0 -n1 php -l
"""


_PHP = r"""
cd lib
php <<'PHP'
<?php
$loader = require 'vendor/autoload.php';
$token = bin2hex(random_bytes(8));
$classes = [];
foreach ($loader->getClassMap() as $class => $file) {
    $file = realpath($file);
    if (!$file) throw new Exception('Autoload target missing');
    if (!str_starts_with($file, getcwd().'/') || str_starts_with($file, getcwd().'/vendor/')) continue;
    if (!class_exists($class) && !interface_exists($class) && !trait_exists($class))
        throw new Exception('Broken autoload');
    $classes[] = $class;
}
if (!$classes) throw new Exception('Empty library');
echo "Verified ".count($classes)." autoload targets\n";
foreach ($classes as $class) {
    $r = new ReflectionClass($class);
    if (!$r->isInstantiable()) continue;
    $ctor = $r->getConstructor();
    if ($r->hasMethod('getRouteResolver') && $r->hasMethod('get') && $ctor &&
            $ctor->getNumberOfRequiredParameters() == 1 &&
            (string)$ctor->getParameters()[0]->getType() === Psr\Http\Message\ResponseFactoryInterface::class) {
        $factory = new class implements Psr\Http\Message\ResponseFactoryInterface {
            public function createResponse(int $code=200, string $reasonPhrase=''): Psr\Http\Message\ResponseInterface {
                throw new Exception('Request should not be dispatched');
            }
        };
        $app = $r->newInstance($factory);
        $app->get('/probe/{id}', function () {});
        $router = $app->getRouteResolver();
        $yes = $router->computeRoutingResults('/probe/'.$token, 'GET');
        $no = $router->computeRoutingResults('/missing', 'GET');
        if ($yes->getRouteArguments()['id'] !== $token || $yes->getRouteStatus() === $no->getRouteStatus())
            throw new Exception('Unexpected dispatch result');
        echo "Verified HTTP routing and missing resource\n";
        echo "\n".getenv('SPK_TRIAL_PROOF')."\n";
        exit(0);
    }
    if ($ctor?->getNumberOfRequiredParameters()) continue;
    if ($r->hasMethod('text') && $r->getMethod('text')->isPublic()) {
        $html = $r->newInstance()->text('**'.$token.'**');
        if (!str_contains($html, '<strong>'.$token.'</strong>')) throw new Exception('Unexpected rendering');
        echo "Autoload and formatted output verified\n";
        echo "\n".getenv('SPK_TRIAL_PROOF')."\n";
        exit(0);
    }
}
throw new Exception('Autoload passed but no supported library probe matched');
PHP
"""


_PYTHON = r"""
python3 -IB -m venv --without-pip /tmp/test-env
python3 -IB -m pip --python /tmp/test-env/bin/python --disable-pip-version-check --no-cache-dir install --no-index --only-binary=:all: --find-links wheels --no-compile wheels/*.whl
python3 -IB -m pip --python /tmp/test-env/bin/python --disable-pip-version-check check
/tmp/test-env/bin/python -IB - "$DIST" <<'CHECK'
import importlib as loader
from importlib import metadata
import http.client, inspect, os, pathlib, re, secrets, subprocess, sys, time
def verified():
    print('\n'+os.environ['SPK_TRIAL_PROOF'])
    sys.exit(0)
dist = metadata.distribution(sys.argv[1])
entries = [ep for ep in dist.entry_points if ep.group=='console_scripts']
token = secrets.token_hex(10)
def check(ok):
    if not ok:
        raise RuntimeError("Unexpected package response")
def run_service(command):
    help_text = subprocess.check_output([command,'serve','--help'],stderr=subprocess.STDOUT,text=True,timeout=20)
    check('--host' in help_text and '--port' in help_text)
    args = [command,'serve','--host','127.0.0.1','--port','18682']
    if '--memory' in help_text:
        args.append('--memory')
    for cycle in range(2):
        proc=subprocess.Popen(args)
        try:
            for attempt in range(120):
                check(proc.poll() is None)
                client=http.client.HTTPConnection("127.0.0.1",18682,timeout=2)
                try:
                    client.request("GET","/")
                    with client.getresponse() as result:
                        check(result.status==200 and result.read(1024).strip() and proc.poll() is None)
                        print('HTTP 200 cycle', cycle+1)
                        break
                except OSError:
                    time.sleep(0.25)
                finally:
                    client.close()
            else:
                raise TimeoutError("Application did not start")
        finally:
            proc.terminate()
            try: proc.wait(5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
if len(entries)==1:
    ep=entries[0]
    check(re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]*',ep.name))
    command=str(pathlib.Path(sys.executable).parent/ep.name)
    help_text=subprocess.check_output([command,'--help'],stderr=subprocess.STDOUT,text=True,timeout=25)
    if re.search(r'^\s+serve\*?\s+',help_text,re.M):
        run_service(command)
        verified()
names = [name for name, owners in metadata.packages_distributions().items()
         if dist.metadata['Name'] in owners and name.isidentifier() and not name.startswith('_')]
if not names: names = [dist.metadata['Name'].lower().replace('-','_')]
for name in names:
    module=loader.import_module(name)
    check(pathlib.Path(module.__file__).resolve().is_relative_to(sys.prefix))
    for cls in list(vars(module).values()):
        if not inspect.isclass(cls) or not cls.__module__.startswith(name): continue
        if hasattr(cls, 'add_url_rule') and hasattr(cls, 'test_client'):
            app=cls('trial')
            app.add_url_rule('/','index',lambda:token)
            check(app.test_client().get('/').data==token.encode())
            print('WSGI client and response verified')
            verified()
        if all(hasattr(cls,k) for k in ('route','get','match')):
            app=cls()
            app.get('/')(lambda: token)
            route,kwargs=app.match({'REQUEST_METHOD':'GET','PATH_INFO':'/'})
            check(route.call(**kwargs)==token)
            print('Router callback verified')
            verified()
    if all(hasattr(module,k) for k in ('command','echo','Context')):
        runner=loader.import_module(name+'.testing').CliRunner()
        cmd=module.command(name='trial')(lambda:module.echo(token))
        result=runner.invoke(cmd)
        check(result.exit_code==0 and result.output.strip()==token)
        print('Command dispatch verified')
        verified()
    if hasattr(getattr(module,'Request',None),'prepare'):
        req=module.Request("GET","http://localhost/",params={'q':token}).prepare()
        check(req.method=='GET' and req.path_url=='/?q='+token)
        print('HTTP request preparation verified')
        verified()
raise RuntimeError("Imported distribution needs a supported runtime assertion")
CHECK
"""


def smoke(ctx):
    if ctx.plan["tool"] == "composer":
        return _PHP
    return "DIST=" + ctx.plan["name"] + "\n" + _PYTHON
