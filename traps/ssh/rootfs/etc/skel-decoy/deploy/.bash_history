cd /opt/backup
./backup.sh
git clone http://git.corp.local:3000/infra/deploy-pipeline.git
cd deploy-pipeline
git pull
cat README.md
exit
